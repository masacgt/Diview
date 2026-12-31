# Diview storage and artifact-cost review (offline, Jan 1 2027)

Base 82939db2 (stage 1); deep offline prototype 6bfba562 considered separately.
No account/R2 census or actual billed value was obtained. The application collector,
Worker, schedules, live storage layout and artifacts are unchanged by this work.
The 10 GB-month account-wide free storage allowance is an input assumption, not a
claim about current entitlement or consumption. Actual monthly billing uses stored
byte-time and shared account usage; projections below are end-of-period byte totals.

## Source audit

| Family | Current pattern | Recommendation |
|---|---|---|
| `catalog/generations/*.json` | Full uncompressed immutable object per publication; retries may publish more per session. Manifest retains active + at most 8 prior IDs; no generation expiry in sync writer. | Largest obvious unbounded duplicate-snapshot risk. Keep hot format and referenced prior generations. Inventory orphan/old generations offline first; compress cold recoverable bytes only after verified references and a separately approved policy. |
| `catalog/current.json`, `publications/current.json` | Mutable compatibility mirrors, one current object each. | Do not drop merely to save one catalog; legacy readers and restoration depend on compatibility. |
| Monthly prices | Established rolling 8-year December and recent 12 verified months; existing expiry rules. | Keep data window, corrections, and verification. No extra expiry. |
| Dividend/split historical events and financial periods | Hot and historical partitions; event archive protects older dividend/split evidence. Financial periodic values are not interchangeable with price snapshots. | Retain historical source/issuer details. Do not discard legitimate history for quota. Compress cold inaccessible archive only when restore/read contract and evidence verified. |
| Legacy migration archive | Already gzip-compressed; old data archived only after verified read-back. | Avoid recompress/double-store; preserve retention rule and original evidence. No new legacy migration. |
| IRBANK issuer index/shards, universe | Current plus bounded alternating shard slots. Stage1 skips identical inactive shard PUTs after full verification. | No new generational mirror; preserve slot/manifest and corrections. |
| Worker analysis/run history | Existing code compacts analysis history and terminal scheduled run logs; latter uses 365-day cutoff and finished terminal-state check. | Keep current safety checks, no broad lifecycle expiration. Accumulate/measure its distinct usage through future approved accounting. |
| Grouped+partition shadow | Separate journal/immutable grouped generations and content-addressed history revisions. Exact digest identical revision avoids new payload write, but changing raw timestamps/provenance produce different content and obsolete revisions grow. | Before cutover, implement reference tracking for current/prior manifests, writer epochs, cache lifetimes, and forensic retention; never delete still-referenced blobs. Grouped minimal synthetic 0.864 MB/session ≈0.65 GB/36mo without expiry, real full schema larger. Avoid unnecessary shadow dual-write in production. |

The Worker explicitly permits active and eight previous catalog generations with a
valid manifest. This is not proof every older generation can be removed: missing-
manifest legacy path can still request exact generation, unknown/manual readers may
exist, and a fresh writer may be preparing an uncommitted generation. Object age and
manifest exclusion alone are insufficient. The offline classifier requires complete,
recent census, explicit external references/recovery holds, verified all-reader and
exclusive-writer fences, all referenced objects present and a minimum 30-day age
grace. It returns review-only keys; no real census has been collected or deletion
implemented. Never broad-delete a prefix or enable lifecycle rules on all market data.

## Catalog growth and compression scenarios (decimal GB)

Synthetic 4,400-row catalog has varied quote values and common field names, not a
copy of production data. The exact 2,687,398-byte JSON compresses to 146,780 bytes
(gzip6 5.46% of original; gzip3 175,879). Deterministic byte checksum and bounded
decompression match exact original; corrupt length and hash refuse verification.
Local Python gzip6 compression + verification was ~0.04s for this fixture, not
production Worker CPU. Use conservative 35% retained compressed size planning ratio,
not the very favorable fixture ratio.

At 21 trading sessions/month for 36 months:

| Assumed full generation size | Publications/session | Generations | Raw growth |
|---:|---:|---:|---:|
| 2.687 MB synthetic | 1 | 756 | 2.03 GB |
| 2.687 MB synthetic | 4 | 3,024 | 8.13 GB |
| 5 MB scenario | 1 | 756 | 3.78 GB |
| 5 MB scenario | 4 | 3,024 | 15.12 GB |
| 10 MB scenario | 1 | 756 | 7.56 GB |

These are incremental amounts; add all existing objects, other services and
storage growth. A single generation size/retention policy cannot guarantee free use.

A 5 MB / 4 publications scenario, 35% cold compressed ratio and 9 hot generations:
about 5.32 GB if every cold object were replaced with compressed recovery bytes,
but 20.40 GB if copied while raw objects remain (transitional duplication). Copies
alone **increase** storage; no raw retirement has been authorized or implemented.
A full cold copy + verification adds ~3,015 Class A PUT and ~6,030 Class B GET for
that 36-month scenario, plus approved inventory/listing and restoration work, and
does not introduce a hot Worker decompression cost when old exact readers remain
on uncompressed hot data. Actual restoration must verify raw digest before publishing.
No blob is to be destroyed until an approved, reversible recovery drill proves access.

## GitHub Actions artifacts

Current workflow explicit retention:
- Yahoo daily exact IRBANK universe snapshot 30 days; structured metrics 90 days.
- IRBANK daily batch report and universe snapshot report each 60 days.
- Android release APK/test artifacts 7 days, migration evidence 14 days.
- Most other Yahoo manual diagnostics 30 days; legacy event audit 7 days.
- JPX anonymous CSV audit artifact retention is unspecified (repository default).

Public standard runner minutes and artifact storage entitlement must be checked
against the account/project plan; no claim of current cost or live settings.
Proposed after approval, only for future artifacts: routine verbose batch logs
14–30 days; duplicate full universe snapshots 14 days, retain exact source/version
hash and keep incident/migration records separately according to recovery needs;
retain structured cost/coverage metrics 90 days until stable monthly measurement,
then compact them rather than drop audit evidence. Android/migration retention
unchanged. Prefer upload one compressed archive for verbose diagnostic data (Actions
artifact tool already compresses); do not store APK/build intermediates in R2.
Explicitly set finite retention for JPX audit rather than repository-dependent
default after owner approves. Never retroactively erase user audit evidence.

For measured artifact compressed size X MB and n runs/day, steady retained volume
is approximately X*n*retention_days MB. E.g. 1 MB daily log, 60 to 14 days reduces
future steady retained volume by 46 MB; calculate each actual artifact and account
entitlement before changing. Reducing retention has no runtime/provider quota effect.

## Proposed rollout ordering

1. Keep stage1 in service; inspect account-wide usage via existing authorized
   read-only metrics only when approved. No repeated full LIST. Separate raw stored
   bytes from billed GB-month. Establish catalog generation count, sizes and frequency.
2. Run review-only planner on an independently obtained and complete exported census,
   verify every reader/writer/manifest and external hold. Publish report, not mutations.
3. If actual growth warrants cold archiving, test restore (hash/complete index),
   preserve hot JSON format, bound size and Class A/B cost, obtain explicit approval
   for copies and any later raw retirement separately. No automated deletion.
4. Integrate retention/reference identities into stage2 producer/reader design
   before activating grouped state or indexed partitions. Budget side-by-side growth
   and cold restoration. Use byte-based preflight threshold (e.g. 60–70% of account
   free allowance for optional work) not hard stop of essential stock updates.
5. Evaluate artifact future retention with evidence. Keep manual tests and operational
   safeguards; do not reduce data quality/refresh rates to save storage.

Offline proof:
`python -m unittest discover -s scripts -p 'test_r2_storage_budget_shadow.py' -v`.
