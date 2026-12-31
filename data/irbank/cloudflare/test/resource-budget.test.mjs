import test from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import { marketReadFixture } from './fixtures/market-read-fixture.mjs';

function productionFixture() {
  const f = marketReadFixture('7203', 'available', true);
  f.documents.set('market/yfinance/v2/financial_revision.json', { revision: 'a'.repeat(32), updated_at: '2026-10-26T00:00:00Z' });
  f.env.PRODUCTION_STORAGE_MODE = 'd1';
  delete f.env.RATE_LIMITER;
  const kv = [];
  const sql = [];
  f.env.APP_DEFINITIONS = { get: async key => {
    kv.push(key);
    return key === 'backend-config:v1' ? '{"market_stale_days":3}' : '{"version":1}';
  }};
  f.env.DB = { prepare(query) {
    sql.push(query);
    const ex = {
      bind: () => ex,
      first: async () => ({ request_count: 1 }),
      all: async () => ({ results: [] }),
      run: async () => ({}),
    };
    return ex;
  }};
  let put = 0;
  f.env.MARKET_DATA.put = () => { put++; throw new Error('unexpected R2 PUT'); };
  const request = path => worker.fetch(new Request('https://example.com' + path), f.env);
  return { f, request, kv, sql, puts: () => put };
}

test('existing D1-independent market GETs do not load unused backend config or fallback D1', async () => {
  for (const path of [
    '/api/v1/security-search?q=7203', '/api/v1/search-catalog',
    '/api/v1/live-quotes?codes=7203', '/api/v1/securities/7203?include_history_bounds=false',
    '/api/v1/financial-data/7203', '/api/v1/financial-data/revision',
  ]) {
    const x=productionFixture();
    const response = await x.request(path);
    assert.equal(response.status, 200, path);
    assert.equal(response.headers.get('content-type'), 'application/json; charset=utf-8');
    assert.deepEqual(x.kv, [], path);
    assert.deepEqual(x.sql, [], path);
    assert.equal(x.puts(), 0, path);
  }
  const x = productionFixture();
  x.f.env.APP_DEFINITIONS.get = async () => { throw new Error('unrelated config unavailable'); };
  x.f.env.DB.prepare = () => { throw new Error('data route unexpectedly accessed D1'); };
  const search = await x.request('/api/v1/security-search?q=7203');
  assert.equal(search.status, 200);
  assert.equal((await search.json()).items[0].code, '7203');
});

test('analysis reuses request config but retains limiter and both D1 definition audits', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-10-27T00:00:00Z') });
  const x = productionFixture();
  const response = await x.request('/api/v1/analysis/7203?target_yield=4');
  assert.equal(response.status, 200);
  const body = await response.json();
  assert.equal(body.code, '7203');
  assert.equal(body.target_yield, 4);
  assert.equal(x.kv.filter(key => key === 'backend-config:v1').length, 1);
  assert.equal(x.sql.filter(query => query.includes('INSERT INTO api_request_log')).length, 1);
  assert.equal(x.sql.filter(query => query.includes('INSERT OR IGNORE INTO app_definition_audit')).length, 2);
  assert.equal(x.puts(), 0);
  // Another request must reread config and run its own limiter (no global cache).
  await x.request('/api/v1/analysis/7203?target_yield=5');
  assert.equal(x.kv.filter(key => key === 'backend-config:v1').length, 2);
  assert.equal(x.sql.filter(query => query.includes('INSERT INTO api_request_log')).length, 2);
  // A limited request still reads the configuration and returns the same retry response.
  const limited = productionFixture();
  limited.f.env.DB.prepare = () => ({bind: () => ({first: async () => ({request_count:301})})});
  const rejected = await limited.request('/api/v1/analysis/7203');
  assert.equal(rejected.status, 429);
  assert.equal(rejected.headers.get('retry-after'), '60');
  assert.deepEqual(await rejected.json(), {error:'rate_limited'});
  assert.equal(limited.kv.filter(key => key === 'backend-config:v1').length, 1);
});

test('financial payload reads normalized split basis once per request, not across requests', async () => {
  const x = productionFixture();
  const basisKey = x.f.base + '/dividend_basis/current.json';
  x.f.documents.set('market/irbank/v1/events/share-splits/7203.json', {
    status:'available', coverage:{disclosures_from:'2020-01-01', disclosures_to:'2030-12-31'},
    events:[{effective_date:'2025-10-01', ratio:2}],
  });
  x.f.documents.set(basisKey, {
    status:'available', generated_at:'2026-10-27T00:00:00Z',
    amount_verification_status:'verified', amount_basis:'current_share_basis_from_raw_yahoo_and_issuer_actions',
    records:[{date:'2025-03-31', amount:20, raw_amount:40, share_adjustment_factor:2,
      source_amount_basis:'historical_share_basis'}],
  });
  const a = await x.request('/api/v1/financial-data/7203');
  assert.equal(a.status, 200);
  await a.json();
  assert.equal(x.f.reads.filter(key => key === basisKey).length, 1);
  x.f.documents.get(basisKey).status = 'review_required';
  const b = await x.request('/api/v1/financial-data/7203');
  assert.equal(b.status, 200);
  await b.json();
  assert.equal(x.f.reads.filter(key => key === basisKey).length, 2);
  assert.equal(x.puts(), 0);
});

test('3000-symbol search keeps original rank/tie ordering and normalizes each code once', async t => {
  const x=productionFixture();
  const source = Array.from({length: 3000}, (_, i) => ({
    code: String(1000 + i), name: '銘柄 ' + String(3999-i),
  })).reverse();
  const catalog=x.f.documents.get('market/yfinance/v2/catalog/current.json');
  catalog.items=source;
  const normalize = String.prototype.normalize;
  const needle = '1';
  const norm = value => normalize.call(String(value),'NFKC').toLowerCase();
  const rank = value => value === needle ? 0 : value.startsWith(needle) ? 1 : 2;
  const expected = source.filter(row => norm(row.code).includes(needle) || norm(row.name).includes(needle))
    .sort((a,b) => rank(norm(a.code)) - rank(norm(b.code)) || a.name.localeCompare(b.name,'ja'))
    .slice(0,30).map(row => row.code);
  let normalizedCodes=0;
  t.mock.method(String.prototype,'normalize',function (form) {
    if (/^\d{4}$/.test(String(this))) normalizedCodes++;
    return normalize.call(this,form);
  });
  const r=await x.request('/api/v1/security-search?q=1');
  assert.equal(r.status,200);
  assert.deepEqual((await r.json()).items.map(row => row.code),expected);
  assert.equal(normalizedCodes, source.length);
  assert.equal(x.puts(),0);
});
