# Diview production-preserving Worker release adapter

## Source and target evidence

This isolated candidate is based on stage3 commit 22e60b4fc96ae4fb044ea2432ef68c9d6dfd77b0. It preserves all seven approved lifecycle changes; no app, collector, workflow or migration source is changed here. It is deliberately separate from PR77 and does not change the primary future R2/DO cutover configuration.

Read-only Cloudflare preflight on 2026-12-31 established the exact prior target:

- Worker: diview-irbank, 100% version 01e763d5-87dd-49d2-a559-e3c66b27d5ca (version #93), deployment ed03e465-19dd-4d67-b44e-896fd7e71f3b, since 11:55:56 JST.
- Version annotation: workers/tag s20-b25685ac; message "Redeploy production dividend rules matching b25685ac with current production bindings". Script ETag 73f4d82ff07c248aa5a515755cf7b53e99518bda3c30bcaa28f473c181b0bf84.
- Existing live bindings: DB D1 e5046cbb-dd81-4f7c-aa25-1e7a2616d8d7; MARKET_DATA R2 diview-market-data; APP_DEFINITIONS KV 5d84fbb50ce947ec8927dbc96c2e504a; MARKET_PRICE_QUEUE diview-market-prices; feedback mail binding and two existing mail variables. ADMIN_SECRET exists as secret_text (value not read). No live RATE_LIMITER DO binding. Only hourly Cron 17 * * * *; compatibility date 2026-10-03; standard usage model, no custom limits/flags.
- The downloaded live script was compared in isolation (capture SHA-256 89a219b59d356baa9ac85f2051a1985472e68736023782c55dfb2ca0e0cf05d4). Exact live D1 SQL, KV/D1 definitions, D1 snapshot/state/history/log persistence and retention, and hourly feedback+analysis handler were confirmed. The compiled script has no DO counter class or R2 analysis-retention state marker. These differences from tracked main originate in the historical PR70 ownership cutover preparation, not the seven approved lifecycle changes.

## Explicit production selector

Use only the new wrangler.production.toml from this adapter commit for an approved production deployment. It retains the existing resource IDs, queues, mail bindings and hourly cron, adds the non-secret PRODUCTION_STORAGE_MODE=d1 selector, and has no Durable Object binding or migration. The existing wrangler.toml remains the other, future cutover configuration and MUST NOT be used for Diview production deployment.

The production mode routes rate-limited traffic to the exact existing D1 counter upsert, and maintains the existing D1-independent list of read endpoints. Definitions use existing KV/D1 fallback and D1 audit. Hourly execution performs existing feedback retry/cleanup, D1 analysis state/history/run logs and existing D1 retention. Its analysis inputs use the newly approved authoritative catalog and identity safeguards; known blocked/confirmed inactive codes are not recalculated or merged as current observations. D1 scheduled snapshots remain constrained to existing D1 securities FK records: no new D1 rows, schema transfer, migrations, ownership cutover or new Cron. New R2-only codes can be analyzed on demand. Legacy R2/DO code is dormant unless independently selected in a non-production configuration.

Compared to production v93, no new D1 rate writes or per-security D1 analysis reads/writes are added. Unchanged-source hourly analysis reads the existing two R2 object HEADs and one small manifest GET for same-generation identity review revision; no additional full catalog read when source is unchanged. Changed source reads the committed catalog once, and checks the manifest again before advancing the D1 source tag. Existing manual data, D1 history and R2 observations are not migrated/deleted.

## Compatibility and release sequencing

Production R2 read-only preflight: existing source snapshot schema2, 4,616 rows, fetched 2026-12-26 06:57 JST; current manifest schema1 active catalog generation 2026-12-30-596ff74e159e4210b86f8d8f55a32f2e. Synthetic legacy committed-schema and new lifecycle/identity tests pass. Old source schema2 is readable by the new collector; first normally scheduled weekday IRBANK API-only refresh upgrades schema when validated, with no manual bulk synchronization.

Preferred sequence: wait required PR CI; publish the exact tested Worker adapter with explicit production config and verify deployment/bindings/current routes; then merge authorized GitHub feature code so the normal scheduled jobs may use new format. Default branch push triggers tests (not a manual production sync unless special study tags are used). Upcoming regular Yahoo 18:37 JST precedes next IRBANK master 02:17 JST; legacy compatibility is required. Do not manually trigger sync or backfill. Verify resource IDs, hourly Cron and retained ADMIN_SECRET name/type before and after; never expose secret values.

Existing v93 gives a known prior rollback target before any new schema/identity quarantine publication. After schema3 or identity revision is published, old collector may not parse the new snapshot and old Worker may ignore quarantine. Use compatible forward-fix/rollback adapter rather than blindly restoring old Worker and old workflows. No R2 restoration or historical overwrite is authorized. Actual production write access was not confirmed; only existing Workers read token succeeded. No other site's token can be substituted.

## Validation (all offline, no deploy)

- Full Node MJS+CJS Worker suites: 168/168 passed (161 stage3 baseline + seven production adapter tests), including existing D1 rate behavior, no new D1 counter on legacy search/quote, D1 history+identity guard, inactive history retained, D1 state/history/log persistence, hourly handler and actual legacy-generation-shaped quote fixture.
- Wrangler 4.136.1 local production-config dry-run succeeded (251.81 KiB, gzip 54.67 KiB at first dry-run; binding list has no DO and correct production IDs). No production call, sync, Worker deploy, D1/R2 mutation or secret value was performed in these tests.
