# Android market read efficiency — independent candidate

## Scope and existing protections (baseline 82939db2)

- Search input is normalized and debounced by 300ms in AddHoldingSheet.
  SearchResultCache retains identity results for 24h, expires/bounds its
  entries, invalidates upon observed generation/review changes; market
  values are excluded from the identity cache. SearchQuoteCache has its
  own 24h lifetime and fetches missing codes only. The short-lived catalog
  fallback has a separate cache and explicitly requested catalog refreshes
  stay fresh. Do not extend these TTLs: it can suppress same-day revisions,
  additions or exclusions.
- MarketRequestSharing already shares only overlapping GETs; it never
  uses a completed success to suppress another network request.
- Startup/foreground price gates are persisted, plus same-day generation
  probes, elapsed-time foreground coalescing and retry handling. Clock
  boundary wakeups are event-driven. Financial/dividend data have their
  own date/contract/version checks. Do not suppress the existing probe on
  the basis of today's local date alone.
- Notifications already run on scheduled morning/evening checkpoints,
  fetch only enabled targets missing an exact-session cache entry,
  batch up to ten codes, stop/retry on incomplete or delayed publication,
  and retain a conservative compatibility path after explicit POST 405.
  Existing notification timing, retries, WorkManager, process restart
  state and portfolio persistence are unchanged.
- The market JSON routes have no confirmed end-to-end ETag/304 protocol
  (other R2/binary routes may expose ETags). A local 304 assumption does
  not save R2 reads and can select an invalid old generation. A future
  server-side immutable-generation cache/protocol needs manifest and
  identity-review validation before it may reuse an object. Do not
  implement a blanket HTTP response cache, change URLs, or inject a
  stale response to reduce billable reads.

## Change

Coalesce **only identical in-flight notification-price read-only POSTs**
`/api/v1/notification-prices`, using the same in-process request-sharing
facility as GET. Exact URL and payload, including ordered codes, session
date and optional run pin, form the key. The public Worker route
validates publication before/after and returns read-only current data
(no feedback or holding update). No completed response is retained,
and data is independently JSON-decoded per caller. Different pins,
dates, batches, and every other POST are independent. On failure each
waiter receives the original exception including Retry-After; subsequent
attempts remain possible under caller policy. The injected transport
isolation boundary remains unchanged. There is no additional local
persistent storage or network, R2 request, storage quota or SDK.

No claim is made that every notification will have an overlapping
request. Benefit exists only when identical operations overlap in
the same application process (e.g. a startup/notification coincidence).
The same request later still checks publication.

## Data-plane planning counts (not billing measurements)

From current committed-path Worker source, successful notification
POST uses two manifest GETs and one committed catalog GET. It selects
requested quote rows in memory, not one R2 GET per code. Core count
is 3 Class B GET per ≤10-code request. Additional config/rate-limit/
fallback reads and failures/retries are excluded; legacy mode differs.
One identical overlapping pair becomes one HTTP request instead of two,
thus avoids 3 core B GETs and one Worker invocation in that case.
No Class A increase. Separate detail/financial APIs are not included.

Core R2 read examples on normal committed path:

| operation | core Class B count |
| --- | --- |
| Repeat cached search/quote | 0 HTTP, 0 incremental core GET |
| First search query reaching Worker | 3 (manifest + catalog + dividend index; legacy may add master) |
| Targeted GET quote group | 3 + K (manifest + catalog + dividend shard manifest + K present distinct two-character shards; fallback extra) |
| Notification POST, <=10 target codes | 3 (two manifests + catalog) |
| Exact-session notification cache hit | 0 incremental HTTP / core GET |

An illustrative active user with N=15 notification targets (2 batches
for one complete targeted refresh), one same-day startup probe, one
unique uncached search and one targeted GET quote group spanning K=5
prefixes results in 2*3 + 3 + 3 + (3+5) = 20 core B/person-day,
excluding detail/financial/history/feedback/config and retry traffic.
With 1,000 such active users and 30 days this is 600,000 core B/month.
If a user-day includes one overlapping identical POST pair, subtract
3 from that scenario's previous core count; if none, subtract zero.
Do not assume the illustrated user, cache rates, or overlap are typical.
Actual Class B consumption must be verified via provider billing;
a Class A-free public read path is a separate Worker objective.
No AdMob integration or paid-service changes are part of this candidate.
