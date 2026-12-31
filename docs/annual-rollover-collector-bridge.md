# Annual portfolio dividend rollover bridge (offline only)

The older 1,106-day endurance test fully exercises collector scheduling,
the representative 1001.T issuer at month/year boundaries, synthetic stock
quotes and publication, but does not feed its annual-dividend records
to Worker and Android. This explicitly invoked bridge adds that link.

1. Run the real existing endurance fixture, exporting its unmodified
   synthetic R2 JSON bytes at final-close publication and the first
   valid session publication over 2026→27, 2027→28, 2028→29. Dec31
   14:59:59Z and 15:00:00Z stages use the same stored data to model JST
   midnight without inventing a market session. The exporter uses the
   existing full collector fixture and blocks external HTTP.
2. Run actual Worker financial-data handler with those raw JSON strings
   in its in-memory R2 mock. Export untouched response JSON strings.
   The explicit test asserts prior completed calendar year status and
   40 DPS (synthetic March/September 20+20) after normal publication,
   without manually constructing annual records or payloads.
3. Run the Android JVM bridge, parsing these exact response bytes via
   FinancialData and calculating the global portfolio dividend years
   with DividendHistory.calculate (100 shares, 4,000 gross actual).
   This is NOT a replacement for the separate Android ViewModel cache
   and actual Compose screen rollover tests; those exercise UI-state
   lifecycle and current-year forecast, which this bridge does not draw.

Use an isolated scratch directory and absolute fixture paths; do not
commit generated fixture files or use a production connection.

```powershell
$env:DIVIEW_ROLLOVER_R2_FIXTURE = "<scratch>/rollover-r2.json"
$env:DIVIEW_ROLLOVER_WORKER_FIXTURE = "<scratch>/rollover-worker.json"
python scripts/yfinance_r2/export_annual_rollover_fixture.py $env:DIVIEW_ROLLOVER_R2_FIXTURE
node --test data/irbank/cloudflare/test/annual-rollover-collector-bridge.mjs
Set-Location kurogane-dividend/android
# Select the configured JDK 17; do not install or launch a physical device.
.\gradlew.bat --offline --max-workers=1 :app:testDebugUnitTest --tests "*AnnualRolloverCollectorBridgeTest"
```

Usual Worker CI glob does not pick the manually named bridge file.
Usual Gradle tests skip the optional bridge when the explicit fixture
path is absent. A targeted run is valid only when that fixture exists
and the bridge test reports executed, not skipped; verify the test XML.
All earlier publication and storage tests stay enabled.
