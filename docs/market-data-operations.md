# Market-data workflow boundaries

The existing GitHub Actions jobs are classified here by purpose. This is an
operator reference, not a new automation: schedules, dispatch inputs, permissions,
concurrency, data layout and action versions remain unchanged.

## Ordinary scheduled operations (JST)

| Workflow | Timing | Purpose |
|---|---|---|
| `yfinance-r2.yml` | Weekdays 18:37, 21:17; Tue–Sat 00:47, 07:47 | Check latest completed exchange session, collect and publish market data. |
| `irbank-v2-dividend-batch.yml` | Daily 02:17 | API-only issuer universe and quota-bounded dividend refresh. |
| `rights-dates-weekly.yml` | Monday 09:17 | Recalculate history-based rights-date estimates. |

The Cloudflare Worker has its own scheduler; a scheduled fetch is not a reason
to dispatch a second workflow manually. Prefer existing publication and run
metadata when confirming that the ordinary jobs ran.

## Validation and read-only inspections

- Android and Worker CI: build and exercise their existing suites without deploying.
- Yahoo `test`: offline sync tests; `check-calendar`: exchange-session check.
- `rights-date-coverage-audit.yml`, Yahoo `split-audit` and
  `yfinance-legacy-event-audit.yml`: read stored data and report coverage or
  discrepancies; no market-data publication.
- `jpx-anonymous-csv-audit.yml`: historical branch-specific audit, not a
  daily operational source.
- Yahoo `benchmark` and branch-specific `yfinance-rate-check.yml` exercise
  collection and can make live provider requests. They are not routine CI;
  inspect the exact jobs before using them (some modes may publish).

## Exceptional writes and legacy maintenance

Do not invoke these as a daily check or because an ordinary run is delayed.
Review the intended scope, confirm target and permissions, and preserve the
previous committed generation before running a separately approved operation.

| Workflow / input | Operation |
|---|---|
| Yahoo `sync` | Explicit collection/publication, subject to the regular market gate. |
| Yahoo `refresh-company-info`, `refresh-financials`, `refresh-all-financials` | Explicit targeted or bulk refresh and publication. |
| Yahoo `generate-income-advice` | Initial advice-catalog generation from stored V2. |
| Yahoo `migrate-financials`, `migrate-irbank-dividends` | Legacy migration. |
| Yahoo `reaggregate-dividend-streaks`, `repair-monthly-prices` | Recompute/repair previously stored data. Reaggregation also has an explicit legacy commit-message trigger: do not use it in routine commits. |
| IRBANK batch with `forecast_codes` | Explicit forecast refresh, distinct from normal cursor progression. |
| `sync-irbank-v2-dividend-shards.yml` | Read canonical index and rebuild verified shard view. |
| `d1-r2-migration.yml` | Manual D1/R2 audit, migration or archival phases; inspect the selected phase and write flags before use. |

The workflow sources remain the executable definition. This inventory deliberately
does not remove manual maintenance or historical audit jobs; it prevents confusion
between those jobs and the normal recurring pipeline.

## Routine Actions resource budget

The ordinary Yahoo calendar gate, Yahoo collection job and weekly rights-date
job check out only the source needed by that job. The Yahoo collector additionally
requires the shared financial unit contract from the Worker tree. CI and manual
migration jobs retain their existing checkouts. Baseline
`82939db2` tree inventory (logical Git blob bytes, not network transfer or
billed storage):

| Job | Tracked files | Logical bytes |
|---|---:|---:|
| Previous full checkout | 14,114 | 882,734,159 |
| Calendar gate | 3 | 6,020 |
| Yahoo market collection | 51 | 888,252 |
| Weekly rights calculation | 3 | 27,539 |

Sparse path smoke tests used temporary directories populated only with the
listed files. The calendar gate preserved the previous four decisions
(published/no retry, published/retry pending, older publication, no publication).
Collector and rights-date CLIs both initialized with --help. Actual Actions
download duration and billed runner minutes are not inferred from logical bytes;
the runner still needs checkout metadata, dependencies and provider collection.

The four Yahoo schedule times are recovery checkpoints, not four unconditional
market downloads: the existing completed-session/retry gate skips collection
if the latest expected session was published without pending retry. IRBANK's
master reuses same-day or weekend snapshots and the batch suppresses regular
same-day duplicate runs. The master and batch separately check remaining quota
before requests; a fresh external consumer can use the shared API budget in
between, so those checks are not redundant. The daily cap (200), per-minute
pacing, retry limits, trading calendar and all publication/coverage safeguards
are unchanged. Do not lower data collection coverage or disable recovery just
to reduce CI runtime. Use offline tests rather than manually dispatching
provider or migration workflows for routine verification.
