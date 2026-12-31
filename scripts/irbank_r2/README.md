# IRBANK data for Cloudflare R2

## Prepare

From the repository root, build one compact overview per security. Overview JSON groups organization details, annual/quarterly/semiannual financial periods, dividends, valuation history, segments, shareholders, and source attribution. `prepare_dataset.py` preserves IRBANK `fields[].unit` metadata as per-record `field_units`; values remain in their source units. For example, financial and segment monetary rows can be `million_jpy`, valuation market capitalization can be `hundred_million_jpy`, and per-share values use `jpy_per_share`. Full daily price and weekly margin histories are separate objects so the app can load them only when needed.

```powershell
python scripts/irbank_r2/prepare_dataset.py
```

The default output is `%LOCALAPPDATA%\Temp\diview-irbank-r2-ready`. It contains a 4-digit/alphanumeric security catalog, a code-to-object index, and a manifest with object sizes and SHA-256 hashes.

JPX-derived prices and margin data are excluded by default. Include them only after confirming the terms permit persistent R2 storage and app use:

```powershell
python scripts/irbank_r2/prepare_dataset.py --include-jpx
```

## Upload

Install the uploader dependency and inspect its dry-run plan first:

```powershell
python -m pip install -r scripts/irbank_r2/requirements.txt
python scripts/irbank_r2/upload_r2.py
```

For an upload, create an S3-compatible R2 key scoped to the `diview-market-data` bucket with Object Read & Write. Upload independently of Wrangler authentication:

```powershell
& "C:\Codex\Diview\scripts\irbank_r2\upload-and-deploy.ps1" -UploadOnly
```

The uploader prompts locally for keys; neither input is echoed. Objects are size-checked after upload. Data files are uploaded before the catalog/index and the manifest is published last. Existing objects are not deleted.

After the R2 upload succeeds, authenticate Wrangler if needed and deploy the Worker:

```powershell
Set-Location "C:\Codex\Diview\data\irbank\cloudflare"
npx wrangler login
Set-Location "C:\Codex\Diview"
& "C:\Codex\Diview\scripts\irbank_r2\upload-and-deploy.ps1" -DeployOnly
```

## R2 layout and Worker API

- `market/irbank/v1/catalog.json`: app search catalog.
- `market/irbank/v1/index.json`: code-to-object index.
- `market/irbank/v1/manifest.json`: dataset version, counts, included families, byte sizes, and hashes.
- `market/irbank/v1/securities/{code}/overview.json`: one-request company/financial/dividend/valuation/segment/shareholder bundle.
- `market/irbank/v1/securities/{code}/dividends.json`: compact dividend-only records for source aggregation.
- `market/irbank/v1/securities/{code}/daily_prices.json`: optional full daily history.
- `market/irbank/v1/securities/{code}/weekly_margin.json`: optional weekly margin history.
- `market/irbank/v1/securities/{code}/jsf_margin.json`: optional JSF daily lending and reverse-fee history (available when included in the prepared snapshot).

## Unified per-security view

IRBANK and Yahoo source snapshots remain available at their existing keys. To also publish a combined, source-attributed object per Japanese security, run this after uploading either source dataset:

```powershell
python scripts/r2_unified/publish_securities.py
```

The output is `market/securities/v1/{code}.json`. It records each provider's source key and update/attribution metadata, and exposes dividend rows grouped under `dividend_history_by_source`; both sources are retained when available, without merging fiscal-year issuer DPS and dated observed distributions. Invalid Yahoo events and exact duplicate date/amount pairs are filtered. After all current bundles publish successfully, stale four-character objects under this managed output prefix are removed; an empty security universe aborts before publishing or pruning. For IRBANK securities without dividend rows, the publisher uses a Yahoo compact dividend object or migrates events from the existing yfinance security history. This script is a legacy compatibility publisher, not part of the scheduled yfinance v2 collection. The scheduled v2 collector uses the weekly IRBANK `/v1/securities` snapshot supplemented by currently listed JPX ETFs and writes `market/yfinance/v2/`; it does not request J-Quants during daily sync or refresh this combined prefix. The Worker may retain item-level compatibility reads while financial fields migrate, but v2 search, quote, dividend-event, and monthly-price routes use the v2 namespace.

The Worker exposes `/api/v1/irbank/catalog`, `/api/v1/irbank/manifest`, `/api/v1/irbank/securities/{code}`, and the optional `/prices` and `/weekly-margin` families. Four-character numeric and alphabetic codes are accepted; five-character codes with a trailing `0` are normalized.

## v2 current dividend index

The manual full refresh and scheduled batch use the same provider request and
forecast parsing code, and the same index publisher. Disclosure normalization
lives in `dividend_forecast_parser.py`; verified index and shard publication
lives in `dividend_index_publication.py`. The entry points retain distinct
forecast update policies: the batch tracks audit and review state, while the
manual refresh retains its legacy policy for codes selected with
`--forecast-codes`. The shared publisher does not decide how to merge those
records or change either workflow's quota.

For the canonical key, the publisher verifies all inactive shards, then the
index, and only then activates the new shard manifest. It advances the financial
revision if the canonical index write was attempted, including when the request
may have succeeded without a response. An alternate `--key` writes and verifies
only that index, without switching the active manifest or advancing the revision.

For an existing active slot, preparation checks each target inactive object's
bytes and serving metadata once before considering a write. An exact match is
already verified and needs no PUT; a missing, changed, or incompatible shard
uses the original PUT and read-back check. Unexpected read errors refuse
publication before the canonical index is written. Initial publication without
a valid active slot uses the original unconditional write path. This reduces
Class A write operations on unchanged shard content without trusting stale
manifest hashes or skipping publication timestamps, cursor/coverage metadata,
the canonical index, manifest, or financial revision. It may require an
additional Class B GET for each changed/missing shard; actual savings depend
on the proportion of unchanged inactive shards and observed traffic.


### Issuer-confirmed share actions and normalized dividend events

`refresh_corporate_actions.py` reads the issuer's annual-report disclosure list and section text from IRBANK Connect, extracts dated split/consolidation ratios, and requires an explicit verified amount basis before normalizing cash-dividend events to the latest share basis. Yahoo `repair=False` by itself is not evidence of an unadjusted input. If a later share action could affect an amount and the input basis is unknown, the run stops before publication, retaining the previous published documents. It is generic by security code; it contains no per-issuer ratio or dividend overrides. The derived action catalog is stored at `market/irbank/v1/events/share-splits/{code}.json`, and normalized events at `market/yfinance/v2/securities/{symbol}/dividend_basis/current.json`. Each event keeps the Yahoo raw amount, applied factor, and issuer filing references. Conflicts and incomplete disclosure retrieval stop publication; R2 writes are read back and SHA-256 checked, then one shared financial revision token is bumped to refresh app-side caches.

Dry-run first; publishing is explicit and capped at 200 IRBANK API requests per invocation:

```powershell
python scripts/irbank_r2/refresh_corporate_actions.py --codes 8303 --from 2017-01-01 --to 2026-11-03 --max-api-requests 100 --output-dir "$env:TEMP\diview-corporate-actions-preview"
python scripts/irbank_r2/refresh_corporate_actions.py --codes 8303 --from 2017-01-01 --to 2026-11-03 --max-api-requests 100 --publish
```

The Worker merges issuer effective dates with nearby same-ratio Yahoo history, prefers the issuer date, serves normalized dividend basis when fresh, and exposes per-period issuer DPS on the current share basis only when action coverage is complete. It preserves source DPS and reports review status without publishing ambiguous same-date values.

予想取得の規範仕様は [`ai_docs/irbank-dividend-forecast-acquisition-spec.md`](../../ai_docs/irbank-dividend-forecast-acquisition-spec.md) を参照。

`refresh_v2_dividends.py` fetches the latest annual actual DPS from `GET /v1/dividends` and can parse current-year `DividendPerShare` forecast facts from IRBANK disclosure documents. The output is `market/yfinance/v2/issuer_dividends/current.json`; the Worker uses this index for current annual DPS and yield. A forecast that cannot be normalized to a single current-share basis stays unavailable. The script checks `/v1/usage` before calling the API, writes to a temporary local JSON file by default, and verifies a read-back when `--publish` is used. A partial publication merges into an existing index and is rejected if no full index exists yet.

Per-security API routes use `market/yfinance/v2/issuer_dividends/shards/current.json` and read only the active shard for the security's first two code characters. Publishers write and verify the inactive A/B shard slot, publish the full index, then switch the manifest. Run `python scripts/irbank_r2/sync_v2_dividend_index_shards.py` once to initialize the shard set from the existing R2 index before deploying a Worker version that reads shards; the manual `sync-irbank-v2-dividend-shards.yml` workflow runs this migration without using IRBANK API quota. The daily batch, full dividend refresh, and yield refresh keep both representations current.

`refresh_v2_dividend_yields.py` pages through `GET /v1/screening?filters=dividendYield:gte:0`, validates the complete result and its attribution, and merges each IRBANK percentage and `as_of` date into the same index without replacing DPS or forecast records. A full refresh is about 38 requests at the current listing size. Dry runs require `--input <local-index.json>`; `--publish` reads the existing R2 object and verifies the uploaded object by SHA-256.

For the complete IRBANK listed-security universe (including market and industry), use the authenticated `/v1/securities` cursor API rather than the older Worker overview catalog. The checkpoint script resumes from the last saved cursor and caps each invocation at 200 requests:

```powershell
python scripts/irbank_r2/fetch_irbank_security_catalog.py --output "$env:USERPROFILE\.cache\irbank-security-catalog.json" --max-api-requests 200
```

The current task intentionally uses the saved 4,000-code snapshot without fetching the remaining cursor pages. Process only those saved codes for forecasts while preserving existing actual DPS and yield data:

```powershell
python scripts/irbank_r2/run_irbank_forecast_daily.py --universe-json "$env:USERPROFILE\.cache\irbank-security-catalog-20261102.json" --max-batches 20 --requests-per-batch 200
python scripts/irbank_r2/audit_irbank_forecast_coverage.py --universe-json "$env:USERPROFILE\.cache\irbank-security-catalog-20261102.json"
```

`run_irbank_forecast_daily.py` consumes only the saved snapshot, does not fetch additional securities pages, and stops before any R2 write when the daily quota is exhausted. Each run allows at most twenty batches of 200 requests. Partial-snapshot metadata stays attached to `batch_sync`; `coverage_complete` remains false because the snapshot has a next cursor. The auditor labels its counts `partial_snapshot_only`. The batch processor preserves existing actual DPS, yield, and unrelated index items. Forecast extraction follows `next_cursor` for up to ten disclosure-list pages and inspects up to eight candidate XBRL documents (18-request worst-case reservation). When a cached forecast's source document is still in the ordered disclosure list, newer candidates are inspected first; only then may the cached value be reused, and only for a future period without split-basis normalization. The batch report counts cache reuses and detail calls avoided. It records a separate `forecast_resolution` for an explicit value/zero, no title-matched disclosure, missing XBRL, missing dividend/distribution element, securities unsupported by the disclosure endpoint, or a case requiring review; the legacy `forecast_status` remains compatible with the Worker. Records without the new audit version are reprocessed so older `empty` results can be classified. Each published batch verifies its SHA-256 read-back. The workflow requires the `IRBANK_API_KEY`, `R2_ACCESS_KEY_ID`, and `R2_SECRET_ACCESS_KEY` credentials.

The regular issuer cursor is independent of forecast priorities. After counting the usage check (including retries), the batch can use up to a quarter of its remaining shared budget for forecasts at their period boundary, unresolved source errors, first checks, or actual-fetch retries. The rest is available to the regular rotation, and its first deferred forecast remains the next cursor even if the remaining calls can still fetch actuals. Availability errors are not zero dividends: a request error preserves the previously confirmed result; an unreadable newer dividend forecast or correction is marked for review, retaining the previous result as evidence without presenting it as the new forecast. Temporary disclosure/XBRL gaps and unresolved newer forecast/correction documents become eligible again after seven days, while normal refresh and backfill still target 60 days. These are scheduling targets, not completion guarantees under the shared quota. The batch report separates source-review items (`forecast_unresolved`), period expiry (`forecast_expired`), and actual priority request use (`priority_requests`). The existing coverage_complete means scheduled checks are current, not that every issuer has a known forecast. forecast_resolution_complete and confirmed_forecast_count/unconfirmed_forecast_count identify incomplete values separately. A proven newer but unreadable disclosure uses the existing Worker-compatible unavailable status; the dated supplement only applies to empty/not_requested, and therefore cannot silently resurrect an older forecast in those cases. The workflow schedule and limits, shared API contract, and Worker routes are unchanged.


If a batch records per-security API or processing failures, it writes and reports its partial result, then exits nonzero so GitHub Actions does not show a false success. The daily wrapper stops issuing further batches, still runs the R2 coverage audit, and then exits nonzero. A `coverage_complete: false` report without per-security failures is not itself an error because the saved universe or initial backfill can intentionally be partial.

```powershell
$env:IRBANK_API_KEY = '<IRBANK Connect API key>'
$env:CLOUDFLARE_ACCOUNT_ID = '<Cloudflare account ID>'
$env:R2_ACCESS_KEY_ID = '<R2 access key>'
$env:R2_SECRET_ACCESS_KEY = '<R2 secret key>'
python scripts/irbank_r2/refresh_v2_dividends.py --forecast-codes 8766 --publish
python scripts/irbank_r2/refresh_v2_dividend_yields.py --publish
python scripts/irbank_r2/refresh_v2_dividend_batch.py --publish --max-api-requests 200 --refresh-days 60
```

Omit `--forecast-codes` to refresh actuals only. Use `--codes 8766 --forecast-codes 8766` for a targeted update; it preserves other securities and existing forecasts in the R2 index. The default full-catalog refresh consumes about one IRBANK request per security, plus selected disclosure-list/document requests, and stops before exceeding the remaining daily quota. Requests are paced below IRBANK's current 60-per-minute limit, so a full-catalog refresh takes about 70 minutes.
