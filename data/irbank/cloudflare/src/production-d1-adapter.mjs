/** Production adapter for the D1/KV ownership observed in Worker v93.
 * Explicitly selected only by wrangler.production.toml. The future DO/R2
 * cutover remains opt-in and is never enabled by this release.
 */
export const productionD1Mode = env => env.PRODUCTION_STORAGE_MODE === 'd1';
const isoNow = () => new Date().toISOString();
async function sha256Hex(value) {
  const bytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value));
  return [...new Uint8Array(bytes)].map(byte => byte.toString(16).padStart(2, '0')).join('');
}

export function d1IndependentRead(pathname) {
  return pathname === '/api/v1/health' || pathname === '/api/v1/security-search'
    || pathname === '/api/v1/search-catalog' || pathname === '/api/v1/live-quotes'
    || pathname === '/api/v1/irbank/manifest' || pathname === '/api/v1/irbank/catalog'
    || pathname.startsWith('/api/v1/financial-data/') || pathname.startsWith('/api/v1/irbank/securities/')
    || pathname.startsWith('/api/v1/securities/');
}

export async function enforceD1RateLimit(env, key, windowSeconds, limit, now) {
  const row = await env.DB.prepare(`INSERT INTO api_request_log(bucket_key, request_count, window_started_at)
    VALUES (?, 1, ?)
    ON CONFLICT(bucket_key) DO UPDATE SET
      request_count=CASE WHEN unixepoch(?) - unixepoch(api_request_log.window_started_at) >= ? THEN 1 ELSE api_request_log.request_count + 1 END,
      window_started_at=CASE WHEN unixepoch(?) - unixepoch(api_request_log.window_started_at) >= ? THEN excluded.window_started_at ELSE api_request_log.window_started_at END
    RETURNING request_count`).bind(key, now, now, windowSeconds, now, windowSeconds).first();
  return Number(row?.request_count || 0) <= Number(limit);
}


export async function auditD1Definition(env, key, definition) {
  if (!definition || !env.DB) return;
  const canonical = JSON.stringify(definition);
  const hash = await sha256Hex(canonical);
  const version = Number(definition.version || 1);
  await env.DB.prepare(
    `INSERT OR IGNORE INTO app_definition_audit(definition_key, version, content_hash, metadata_json)
     VALUES (?, ?, ?, ?)`
  ).bind(key, version, hash, JSON.stringify({ source: env.APP_DEFINITIONS ? "kv_or_d1" : "d1", observed_at: isoNow() })).run();
}

export async function d1DefinitionItems(env, key) {
  if (env.APP_DEFINITIONS) {
    const raw = await env.APP_DEFINITIONS.get(key);
    if (raw) {
      const parsed = JSON.parse(raw);
      return Array.isArray(parsed) ? parsed : parsed;
    }
  }
  const queries = {
    "diagnosis-definitions:v1": `SELECT min_score, max_score, grade, title, comment
      FROM diagnosis_bands ORDER BY min_score DESC`,
    "valuation-scenarios:v1": `SELECT id, per_max, pbr_max, title, badge, comment
      FROM valuation_scenarios ORDER BY id`
  };
  const query = queries[key];
  if (!query) return [];
  const result = await env.DB.prepare(query).all();
  return result.results || [];
}

export async function d1DefinitionDocument(env, key) {
  if (env.APP_DEFINITIONS) {
    const raw = await env.APP_DEFINITIONS.get(key);
    if (raw) return JSON.parse(raw);
  }
  const row = await env.DB.prepare(
    "SELECT value_json FROM app_definition_documents WHERE definition_key = ?"
  ).bind(key).first();
  return row ? JSON.parse(row.value_json) : null;
}

export async function persistD1Snapshot(env, security, snapshot) {
  const previous = await env.DB.prepare(
    "SELECT analysis_json FROM stock_analysis_state WHERE security_code = ?"
  ).bind(security.security_code).first();
  const payload = JSON.stringify(snapshot);
  let historyChanged = true;
  if (previous?.analysis_json) {
    try {
      const oldSnapshot = JSON.parse(previous.analysis_json);
      const newSnapshot = JSON.parse(payload);
      delete oldSnapshot.observed_at;
      delete newSnapshot.observed_at;
      if (oldSnapshot.freshness) delete oldSnapshot.freshness.market_generated_at;
      if (newSnapshot.freshness) delete newSnapshot.freshness.market_generated_at;
      historyChanged = JSON.stringify(oldSnapshot) !== JSON.stringify(newSnapshot);
    } catch {
    }
  }
  const statements = [];
  if (historyChanged) {
    statements.push(env.DB.prepare(
      `INSERT INTO stock_analysis_history(
        security_code, observed_at, market_date, definition_version, overall_score, overall_grade,
        buy_zone_status, buy_zone_ratio, anomaly_flags_json, metrics_json, analysis_json
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(
      security.security_code,
      snapshot.observed_at,
      snapshot.market_date,
      snapshot.definition_version,
      snapshot.analysis.overall_score,
      snapshot.analysis.overall_grade,
      snapshot.buy_zone?.status ?? null,
      snapshot.buy_zone_ratio,
      JSON.stringify(snapshot.anomalies),
      JSON.stringify(snapshot.values),
      payload
    ));
  }
  statements.push(env.DB.prepare(
    `INSERT INTO stock_analysis_state(
        security_code, last_observed_at, market_date, definition_version, overall_score, overall_grade,
        buy_zone_status, buy_zone_ratio, anomaly_flags_json, analysis_json
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT(security_code) DO UPDATE SET
        last_observed_at=excluded.last_observed_at,
        market_date=excluded.market_date,
        definition_version=excluded.definition_version,
        overall_score=excluded.overall_score,
        overall_grade=excluded.overall_grade,
        buy_zone_status=excluded.buy_zone_status,
        buy_zone_ratio=excluded.buy_zone_ratio,
        anomaly_flags_json=excluded.anomaly_flags_json,
        analysis_json=excluded.analysis_json`
  ).bind(
    security.security_code,
    snapshot.observed_at,
    snapshot.market_date,
    snapshot.definition_version,
    snapshot.analysis.overall_score,
    snapshot.analysis.overall_grade,
    snapshot.buy_zone?.status ?? null,
    snapshot.buy_zone_ratio,
    JSON.stringify(snapshot.anomalies),
    payload
  ));
  await env.DB.batch(statements);
}

export async function compactD1AnalysisHistory(env) {
  await env.DB.prepare(`DELETE FROM stock_analysis_history
    WHERE observed_at < datetime('now','-30 days')
      AND id NOT IN (
        SELECT MAX(id) FROM stock_analysis_history
        WHERE observed_at < datetime('now','-30 days')
        GROUP BY security_code, date(observed_at)
      )`).run();
  await env.DB.prepare(`DELETE FROM stock_analysis_history
    WHERE observed_at < datetime('now','-365 days')
      AND id NOT IN (
        SELECT MAX(id) FROM stock_analysis_history
        WHERE observed_at < datetime('now','-365 days')
        GROUP BY security_code, strftime('%Y-%m', observed_at)
      )`).run();
  await env.DB.prepare(`DELETE FROM api_request_log WHERE window_started_at < datetime('now','-1 day')`).run();
  await env.DB.prepare(`DELETE FROM scheduled_run_log WHERE started_at < datetime('now','-365 days')`).run();
}


export async function readD1DefinitionAudit(env) {
  const result = await env.DB.prepare(
    `SELECT definition_key, version, content_hash, updated_at, metadata_json
     FROM app_definition_audit ORDER BY updated_at DESC LIMIT 100`
  ).all();
  return { items: (result.results || []).map(row => ({ ...row, metadata: JSON.parse(row.metadata_json || '{}') })) };
}

export async function readD1AnalysisHistory(env, code) {
  const result = await env.DB.prepare(
    `SELECT observed_at, market_date, definition_version, overall_score, overall_grade,
            buy_zone_status, buy_zone_ratio, anomaly_flags_json, metrics_json, analysis_json
     FROM stock_analysis_history WHERE security_code = ? ORDER BY observed_at DESC LIMIT 90`
  ).bind(code).all();
  return { items: (result.results || []).map(row => ({ ...row, anomaly_flags: JSON.parse(row.anomaly_flags_json || '[]'),
    metrics: JSON.parse(row.metrics_json || '{}'), analysis: JSON.parse(row.analysis_json || '{}') })) };
}

export async function readD1HealthRows(env) {
  let latestRun = null, quoteRun = null, d1Available = true;
  try {
    latestRun = await env.DB.prepare(`SELECT started_at, finished_at, status, processed, failed FROM scheduled_run_log ORDER BY id DESC LIMIT 1`).first();
    quoteRun = await env.DB.prepare(`SELECT run_date, total_batches, enqueued_batches, completed_batches,
      processed_symbols, failed_batches, market_data_date, status, last_batch_at, completed_at
      FROM market_price_refresh_runs ORDER BY run_date DESC LIMIT 1`).first();
  } catch {
    d1Available = false;
  }
  return { latestRun, quoteRun, d1Available };
}

/** Exact D1 log/state/history ownership and retention, with new lifecycle guards.
 * No securities inserts or D1 schema migration. Newly discovered R2-only codes
 * can be analyzed on demand; scheduled D1 snapshots keep existing FK ownership.
 */
export async function runD1ScheduledAnalysis(env, helpers) {
  const runStartedMs = Date.now();
  const startedAt = isoNow();
  const log = await env.DB.prepare(`INSERT INTO scheduled_run_log(run_type, started_at, status) VALUES ('analysis', ?, 'running')`).bind(startedAt).run();
  const runId = log.meta?.last_row_id;
  let processed = 0, failed = 0;
  const failureSamples = [];
  try {
    const { stockDefs, watchDefs } = await helpers.loadDefinitions(env);
    const config = await helpers.backendConfig(env);
    await Promise.all([auditD1Definition(env, 'stock-analysis-definitions:v1', stockDefs),
      auditD1Definition(env, 'watchlist-analysis-definitions:v1', watchDefs)]);
    const latestState = await env.DB.prepare(`SELECT value_json FROM backend_state WHERE state_key = 'analysis_source'`).first();
    const [catalogObject, financialRevisionObject, manifest] = await Promise.all([
      env.MARKET_DATA?.head('market/yfinance/v2/catalog/current.json'),
      env.MARKET_DATA?.head('market/yfinance/v2/financial_revision.json'),
      helpers.readManifest(env),
    ]);
    if (manifest && !helpers.manifestActiveGeneration(manifest)) throw new Error('Current market manifest invalid; prior D1 analysis retained');
    const identityRevision = manifest?.value?.identity_review_revision || null;
    const sourceTag = JSON.stringify({
      analysis_contract: 2,
      catalog_etag: catalogObject?.httpEtag || catalogObject?.etag || null,
      financial_revision_etag: financialRevisionObject?.httpEtag || financialRevisionObject?.etag || null,
      stock_version: stockDefs.version || 1, watch_version: watchDefs.version || 1,
      ...(identityRevision ? { identity_review_revision: identityRevision } : {}),
    });
    const sourceChanged = latestState?.value_json !== sourceTag;
    const catalog = sourceChanged ? await helpers.readCatalog(env, '', manifest) : null;
    if (sourceChanged && !catalog) throw new Error('Current market catalog unavailable; prior D1 analysis retained');
    const allRows = sourceChanged
      ? (await env.DB.prepare('SELECT security_code, security_code_display, name, metrics_json FROM securities ORDER BY security_code').all()).results || []
      : [];
    const blocked = helpers.identityReviewCodes(catalog);
    const master = helpers.listingMasterMap(catalog);
    const quoteByCode = new Map((catalog?.items || []).map(row => [row.code, row]));
    const securities = allRows.filter(row => {
      const code = helpers.normalizeCode(row.security_code_display);
      return code && !blocked.has(code) && (!master || master.get(code)?.listing_status === 'active');
    });
    const analysisStartedMs = Date.now();
    for (let offset = 0; offset < securities.length; offset += helpers.concurrency) {
      const group = securities.slice(offset, offset + helpers.concurrency);
      await Promise.all(group.map(async security => {
        const code = helpers.normalizeCode(security.security_code_display);
        try {
          const listing = master?.get(code);
          const input = await helpers.loadInput(env, { ...security, name: listing?.name || security.name }, {
            catalogItem: quoteByCode.get(code) || null, activeUniverseMember: Boolean(listing),
            listing, committedMarketDate: helpers.committedDate(catalog),
          });
          const base = await helpers.buildSnapshot(env, { ...security, name: listing?.name || security.name }, null,
            { stockDefs, watchDefs, config, input, skipDefinitionAudit: true });
          await persistD1Snapshot(env, security, base);
          processed += 1;
        } catch (error) {
          failed += 1;
          if (failureSamples.length < 20) failureSamples.push({ security_code: code, error: String(error?.name || 'Error').slice(0, 80) });
        }
      }));
    }
    const analysisDurationMs = Date.now() - analysisStartedMs;
    // Recheck the current immutable catalog/review revision before advancing
    // the state tag; a concurrent publication must not be considered completed.
    const finalManifest = sourceChanged ? await helpers.readManifest(env) : manifest;
    const samePublication = finalManifest?.value?.active_generation === manifest?.value?.active_generation &&
      finalManifest?.value?.identity_review_revision === manifest?.value?.identity_review_revision;
    const sourceTagAdvanced = sourceChanged && failed === 0 && samePublication;
    if (sourceTagAdvanced) await env.DB.prepare(`INSERT INTO backend_state(state_key, value_json, updated_at) VALUES ('analysis_source', ?, ?) ON CONFLICT(state_key) DO UPDATE SET value_json=excluded.value_json, updated_at=excluded.updated_at`).bind(sourceTag, isoNow()).run();
    const cleanupStartedMs = Date.now();
    await compactD1AnalysisHistory(env);
    const durations = { analysis_ms: analysisDurationMs, cleanup_ms: Date.now() - cleanupStartedMs, total_ms: Date.now() - runStartedMs };
    if (runId) await env.DB.prepare(`UPDATE scheduled_run_log SET finished_at=?, status=?, processed=?, failed=?, metadata_json=? WHERE id=?`).bind(isoNow(), failed ? 'partial' : 'success', processed, failed, JSON.stringify({ source_changed: sourceChanged, source_tag_advanced: sourceTagAdvanced, failure_samples: failureSamples, durations_ms: durations }), runId).run();
    return { processed, failed, source_changed: sourceChanged, source_tag_advanced: sourceTagAdvanced, failure_samples: failureSamples, durations_ms: durations, observed_at: isoNow() };
  } catch (error) {
    if (runId) await env.DB.prepare(`UPDATE scheduled_run_log SET finished_at=?, status='failed', processed=?, failed=?, metadata_json=? WHERE id=?`).bind(isoNow(), processed, failed + 1, JSON.stringify({ error: String(error?.message || error), durations_ms: { total_ms: Date.now() - runStartedMs } }), runId).run();
    throw error;
  }
}

