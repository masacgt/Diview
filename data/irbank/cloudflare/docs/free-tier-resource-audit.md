# Worker free-tier resource audit — local candidate

Scope: stage-one Worker source at 82939db2; no production calls, credentials,
settings, migration, user data, or deployment. The separate deep Class A
inventory contract is not included here. The following counts are deterministic
fixture operations or scenario estimates, not Cloudflare billing measurements.
Account plan allowances must be checked against the current dashboard/docs;
the working assumptions discussed with the owner are R2 A 1M/month, B
10M/month, storage 10 GB-month, D1 5M reads/100K writes per day, KV 100K reads/day,
Workers 100K requests/day. Other projects share the account; no zero-price
guarantee follows from these estimates.

## Candidate changes (low risk)

1. index.js: production D1-independent GET routes already exempted from the D1
   rate limiter do not use backend-config (except health). Skip that unused KV
   read and its D1 fallback. This also prevents an unrelated unavailable/malformed
   config from blocking these data reads. The exemption itself is unchanged;
   rate-limited endpoints, analysis, feedback, health and J-Quants retain config,
   retry-after and existing protections. Analysis reuses the same request's
   already loaded config instead of a second load. No cross-request config cache.
2. readV2FinancialPayload: reuse its already retrieved normalized dividend
   basis when passing share-action evidence to applyDividendPolicy; prevents a
   duplicate Class B GET and inconsistent basis revisions within one request.
   No freshness/identity/forecast rule changes, and subsequent requests reread.
3. security-search: compute normalized code and rank once per row matched,
   rather than repeating normalization inside sort comparisons. Compare rank
   and locale name with exactly the original order/tie rule; do not change
   filters, result cap, displayed values or upstream IO.

A fixed-Date production D1 fixture experiment compared exact baseline Worker
source to candidate: every HTTP status, JSON payload, header, D1 SQL sequence,
LIST and PUT count identical across 10 representative paths.

| Route | R2 GET before→after | KV reads before→after | D1 SQL statements before→after |
|---|---:|---:|---:|
| security-search | 4→4 | 1→0 | 0→0 |
| search-catalog | 3→3 | 1→0 | 0→0 |
| live-quotes | 5→5 | 1→0 | 0→0 |
| security detail (no bounds) | 7→7 | 1→0 | 0→0 |
| financial data with share action | 12→11 | 1→0 | 0→0 |
| financial revision | 1→1 | 1→0 | 0→0 |
| analysis with share action | 14→13 | 4→3 | 4→4 |
| dividend-months | 6→6 | 1→1 | 1→1 |
| share-split-history | 5→5 | 1→1 | 1→1 |
| health | 4→4 | 3→3 | 2→2 |

When backend config is absent from KV, one existing D1 fallback query per
unneeded fetch is eliminated as well; when present, as in the fixture, there
is no D1 read-count change. D1 SQL statements do not equal billed rows read/written.
Search 3,000 synthetic codes: exactly 3,000 code normalization calls with same
rank/tie order. Old implementation adds two code normalizations per sort
comparison among matching candidates; CPU time is unmeasured. No global state,
cache retention, user response cache, or new data file is introduced.

Illustrative combined journey (one each: search, catalog, quote, detail,
financial and analysis): fixture GET 45→43 if both payloads have share actions;
KV 9→3. At 3,000 journeys/day this is 27K→9K KV reads/day and at most 6K fewer GET/day
(180K/month). At ten journeys per user/day (30K journeys), KV 270K→90K/day,
already near the assumed daily allowance before other workloads; Worker
requests remain 180K/day (above assumed free request allowance), GET 40.5M→38.7M
over 30 days (above 10M B). Real device workflows/cache hit rate, portfolio
size, data availability and history depth change those estimates. Savings are
proportional to actual usage; do not claim all users make this journey.
Age-dependent and issuer identity checks are retained.

## Remaining resource risks and next steps (not automatically changed)

### R2 / public shared cache / CPU
* Current request-local profile/current cache already deduplicates GETs and
  clones consumer copies. Do not clone full catalogs or issuer indexes across
  each request. Worker search/catalog/quote paths still parse potentially
  thousands of rows and serialize JSON every invocation. Search returns only
  30 matches, but full search-catalog is much larger. Prefer the existing
  client-side targeted requests, bounded page sizes and refresh-by-version.
* Immutable generation catalogs could theoretically be cached by exact
  generation, but each live request must still validate current manifest
  identity review/pending state and allowed generation. Mutable IRBANK issuer
  index/shards, current security documents and financial revision influence
  output independently. Catalog generation alone is **not** a complete response
  version. Existing mutable GET/HEAD rechecks in notification and scheduled
  analysis are safety barriers. Do not deduplicate those across a request or
  reuse stale values across requests.
* ETag/conditional GET is still one Class B operation, even if no body; it may
  reduce transferred bytes/parse CPU but not billed GET count. A future bounded,
  generation-addressed public-only response cache needs all authoritative
  revision pointers, fresh identity checks, per-route request parameter keys,
  capped memory/expiry, verified legacy client handling, no user-specific
  targets/portfolio/feedback/receipt/admin/session/IP data. No Cache-Control,
  conditional response/304, headers, user permissions or rate limit changes now.
* Public JSON body caching can reduce CPU only once complete source revisions
  exist. Avoid unbounded per-isolate maps and speculative GETs. No actual
  Cloudflare CPU/memory measurement available; local operation counts and
  normalization counts are proxies. R2 egress assumptions do not remove billing
  for requests. Deep partition-index work is separate.

### D1
* production-d1-adapter:20–27 implements rate limit row increment/return for
  protected endpoints; do not delete, batch across users, or bypass it. Independent
  GET exemptions predate this change. AuditD1Definition:31–39 uses hash and
  INSERT OR IGNORE; repeated observations incur query/index work but preserving
  audit and definition changes is required, so no unsafe isolate-local skip.
* persistD1Snapshot:73–139 reads prior state then atomically batches one state row
  insert/update plus a changed-history row, maintaining historical values.
  At 4,430 fully eligible securities one full successful run can update 4,430
  state rows and create up to 4,430 history rows, before indexes. Changed-source
  retries can multiply that. Existing source-tag skip for unchanged source
  intact; no safe partial-scan skip without complete dependency-generation
  evidence (including mutable issuer data and freshness). Do not mark incomplete
  results as complete simply to avoid I/O.
* compactD1AnalysisHistory:142–158 runs four SQL statements every hourly run.
  First two scan older history and group by security/date or security/month;
  schema has observed_at and security_code+observed_at indexes, but grouped
  expressions can still revisit many retained rows. At 4,430 stocks with one
  retained daily sample, 335 older days could represent ~1.48M rows (actual
  trading days/changed rows fewer); repeated hourly scans can be a significant
  D1 read-quota risk. Measure rows_read metadata, account usage and query plan,
  then consider an explicitly approved daily bounded compaction with durable
  completion/failure retry, retention tolerances and indexes. Do not change
  retention cadence, auto-delete history or create new schema in this candidate.
* Feedback support records expire at 90 days, separate pending-email path
  retries up to 20 per hourly cron, with existing leases/duplicate protection.
  Keep all of this even when no work. Do not share-cache or expose user feedback.
  Admin authentication, deletes, protected endpoints remain untouched.

### KV / DO / queue / cron
* wrangler.production.toml binds APP_DEFINITIONS KV, D1 Database, MARKET_DATA R2,
  legacy price queue producer/consumer/DLQ and email. No DO binding; the
  RateLimitCounter class is alternate cutover mode, so DO activity is not a
  production improvement opportunity unless a separately authorized migration
  is warranted. Don't replace D1 limiter with DO simply to shift costs.
* KV definitions are read by actual analysis/health and rate limit paths.
  Mutable definition caching across requests could delay rule changes; current
  candidate removes only provably unused or repeated request config reads.
* Worker queue handler simply ACKs any residual legacy collector message;
  no send/sendBatch code path in current Worker. Binding existence alone is
  not a billable message. Verify real producer, consumer, DLQ/backlog and
  operation metrics before any removal. Do not drop/ignore queued messages.
* Production hourly cron :17 always retries feedback, purges expired feedback,
  and invokes D1 analysis. Even an unchanged source records log start/finish
  (two log row writes per run, 48/day), audits definitions, fetches source
  metadata (two R2 HEAD + one manifest GET; ~72/day baseline), and runs cleanup.
  Don't disable cron, logging or retry merely because a recent run was empty.
  A future measured separation of housekeeping cadence from analysis publication
  could save repetitive D1 scans without dropping necessary email/retention/
  alert operations, but requires explicit schedule and failure-recovery review.
* Worker requests/CPU and queue operations cannot be inferred from D1/R2/KV
  counts. Use actual account/Worker measurements and budgets. Client fetch
  dedup/refresh cadence often reduces *all* resource types simultaneously;
  coordinate with the separate Android and grouped producer work rather than
  shifting paid operations between products.

No production or infrastructure config changes. Keep the staged test and
baseline evidence separate from any later release authorization.
