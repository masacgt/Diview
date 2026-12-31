import test from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import { marketReadFixture } from './fixtures/market-read-fixture.mjs';

test('security search includes R2 IRBANK master entries without quote data or D1 access', async () => {
  const f = marketReadFixture('7203');
  f.documents.set('market/irbank/v1/catalog.json', {
    count: 1,
    securities: [{ code: '1301', name: 'IRBANK only security', edinet_code: 'E00012', has_overview: true }],
  });
  f.documents.set('market/yfinance/v2/universe/current.json', {
    securities: [{ code: '1301', symbol: '1301.T', name: 'IRBANK only security', status: 'active' }],
  });
  f.documents.set('market/yfinance/latest_market_data.json', {
    securities: [{ symbol: '1301.T', latest_daily_price: { close: 1234, date: '2026-10-26' } }],
  });
  f.env.DB.prepare = () => { throw new Error('security search must not access D1'); };

  for (const query of ['1301', 'IRBANK only']) {
    const response = await worker.fetch(
      new Request(`https://example.com/api/v1/security-search?q=${encodeURIComponent(query)}`), f.env,
    );
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.items.length, 1);
    assert.equal(body.items[0].code, '1301');
    assert.equal(body.items[0].name, 'IRBANK only security');
    assert.equal(body.items[0].price, null);
    assert.equal(body.items[0].yield_rate, null);
  }

  const detailResponse = await worker.fetch(
    new Request('https://example.com/api/v1/securities/1301'), f.env,
  );
  assert.equal(detailResponse.status, 200);
  const detail = await detailResponse.json();
  assert.equal(detail.code, '1301');
  assert.equal(detail.name, 'IRBANK only security');
  assert.equal(detail.market_price, null);
  assert.equal(detail.dividend_status, 'unknown');
  assert.equal(detail.data_retrieval.processing_status, 'master_only');

  f.documents.set('market/irbank/v1/catalog.json', { count: 0, securities: [] });
  f.reads.length = 0;
  const analysisResponse = await worker.fetch(
    new Request('https://example.com/api/v1/analysis/1301'), f.env,
  );
  assert.equal(analysisResponse.status, 200);
  const analysis = await analysisResponse.json();
  assert.equal(analysis.code, '1301');
  assert.equal(analysis.name, 'IRBANK only security');
  assert.equal(analysis.market_date, null);
  assert.equal(f.reads.includes('market/yfinance/latest_market_data.json'), false,
    'an active universe member without a v2 quote must not fall back to a legacy price');
});

test('security search uses the IRBANK display name and preserves YFinance quote fields', async () => {
  const f = marketReadFixture('7203');
  const catalog = f.documents.get('market/yfinance/v2/catalog/current.json');
  catalog.items[0].name = 'YFinance catalog label';
  catalog.items[0].price = 3210;
  f.documents.set('market/irbank/v1/catalog.json', {
    count: 1,
    securities: [{ code: '7203', name: 'IRBANK master label', has_overview: true }],
  });
  f.env.DB.prepare = () => { throw new Error('security search must not access D1'); };

  const response = await worker.fetch(
    new Request('https://example.com/api/v1/security-search?q=IRBANK%20master%20label'), f.env,
  );
  assert.equal(response.status, 200);
  const body = await response.json();
  assert.equal(body.items.length, 1);
  assert.equal(body.items[0].code, '7203');
  assert.equal(body.items[0].name, 'IRBANK master label');
  assert.equal(body.items[0].price, 3210);

  const staleNameSearch = await worker.fetch(
    new Request('https://example.com/api/v1/security-search?q=YFinance%20catalog%20label'), f.env,
  );
  assert.equal((await staleNameSearch.json()).items.length, 0);
});

test('empty issuer records remain unknown across security, quotes, and search; explicit zero remains no dividend', async () => {
  for (const [fixtureStatus, expected] of [['unknown', 'unknown'], ['no_dividend', 'no_dividend']]) {
    const f = marketReadFixture('8984', fixtureStatus);
    const current = f.documents.get(`${f.base}/current.json`);
    current.dividend = { trailing_12_month_per_share: 6571 };
    const paths = ['/api/v1/securities/8984', '/api/v1/live-quotes?codes=8984', '/api/v1/security-search?q=8984', '/api/v1/search-catalog'];
    for (const path of paths) {
      const response = await worker.fetch(new Request(`https://example.com${path}`), f.env);
      assert.equal(response.status, 200, path);
      const body = await response.json();
      const item = body.items?.[0] ?? body;
      assert.equal(item.dividend_status, expected, path);
      const dps = item.annual_dividend_per_share ?? item.dividend?.annual_dps ?? null;
      assert.equal(dps, fixtureStatus === 'unknown' ? null : 0, path);
    }
  }
});

test('search and live quote use the same recent forward DPS and current price', async () => {
  const f = marketReadFixture('4502');
  const row = f.documents.get('market/yfinance/v2/catalog/current.json').items[0];
  row.security_type = 'equity';
  const current = f.documents.get(`${f.base}/current.json`);
  current.price.close = 6452;
  current.statistics.dividendRate = 204;
  current.statistics.dividendYield = 0.025;
  current.statistics_last_fetched_at = new Date().toISOString();
  current.field_status.statistics_dividendRate = 'available';
  for (const path of ['/api/v1/security-search?q=4502', '/api/v1/live-quotes?codes=4502']) {
    const body = await (await worker.fetch(new Request(`https://example.com${path}`), f.env)).json();
    assert.equal(body.items[0].annual_dividend_per_share, 204, path);
    assert.equal(body.items[0].yield_rate, 3.1618, path);
    assert.equal(body.items[0].dividend_source, 'Yahoo Finance via yfinance', path);
    assert.equal(body.items[0].dividend_period, 'forward_12_month_estimate', path);
  }
  const detail = await (await worker.fetch(new Request('https://example.com/api/v1/securities/4502'), f.env)).json();
  assert.equal(detail.dividend.annual_dps, 204);
  assert.equal(detail.market_yield_rate, 3.1618);
  assert.equal(detail.market_yield_source, 'calculated_from_yfinance_dividend_and_quote');
  current.statistics_last_fetched_at = new Date(Date.now() - 46 * 86400000).toISOString();
  const stale = await (await worker.fetch(new Request('https://example.com/api/v1/security-search?q=4502'), f.env)).json();
  assert.equal(stale.items[0].annual_dividend_per_share, 100);
  assert.equal(stale.items[0].dividend_period, 'issuer_reported_fiscal_year');
});

test('a zero Yahoo estimate does not turn missing issuer data into confirmed no dividend', async () => {
  const f = marketReadFixture('4502', 'unknown');
  f.documents.get('market/yfinance/v2/catalog/current.json').items[0].security_type = 'equity';
  const current = f.documents.get(`${f.base}/current.json`);
  current.statistics.dividendRate = 0;
  current.statistics_last_fetched_at = new Date().toISOString();
  const body = await (await worker.fetch(new Request('https://example.com/api/v1/security-search?q=4502'), f.env)).json();
  assert.equal(body.items[0].dividend_status, 'unknown');
  assert.equal(body.items[0].annual_dividend_per_share, null);
  assert.equal(body.items[0].yield_rate, null);
});

test('a known J-REIT can use a recent Yahoo forward estimate when issuer forecast is missing', async () => {
  const f = marketReadFixture('8953', 'unknown');
  const row = f.documents.get('market/yfinance/v2/catalog/current.json').items[0];
  row.security_type = 'reit';
  row.price = 105500;
  const current = f.documents.get(`${f.base}/current.json`);
  current.price.close = 105500;
  current.statistics.dividendRate = 6000;
  current.statistics_last_fetched_at = new Date().toISOString();
  current.field_status.statistics_dividendRate = 'available';
  for (const path of ['/api/v1/security-search?q=8953', '/api/v1/live-quotes?codes=8953', '/api/v1/securities/8953']) {
    const body = await (await worker.fetch(new Request(`https://example.com${path}`), f.env)).json();
    const item = body.items?.[0] ?? body;
    assert.equal(item.annual_dividend_per_share ?? item.dividend?.annual_dps, 6000, path);
    assert.equal(item.yield_rate ?? item.market_yield_rate, 5.6872, path);
    assert.equal(item.dividend_period ?? item.dividend?.dividend_period, 'forward_12_month_estimate', path);
  }
  row.price = 120000;
  row.quote_date = '2026-10-30';
  current.price.date = '2026-10-26';
  for (const path of ['/api/v1/security-search?q=8953', '/api/v1/live-quotes?codes=8953']) {
    const body = await (await worker.fetch(new Request(`https://example.com${path}`), f.env)).json();
    assert.equal(body.items[0].price, 120000, path);
    assert.equal(body.items[0].yield_rate, 5, path);
    if (body.items[0].quote_date) assert.equal(body.items[0].quote_date, '2026-10-30');
  }
  const japanDateDaysAgo = days => new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Tokyo', year: 'numeric', month: '2-digit', day: '2-digit',
  }).format(new Date(Date.now() - days * 86400000));
  current.statistics_last_fetched_at = `${japanDateDaysAgo(45)}T00:00:00+09:00`;
  let body = await (await worker.fetch(new Request('https://example.com/api/v1/security-search?q=8953'), f.env)).json();
  assert.equal(body.items[0].annual_dividend_per_share, 6000);
  current.statistics_last_fetched_at = `${japanDateDaysAgo(46)}T00:00:00+09:00`;
  body = await (await worker.fetch(new Request('https://example.com/api/v1/security-search?q=8953'), f.env)).json();
  assert.equal(body.items[0].annual_dividend_per_share, null);
  current.statistics_last_fetched_at = `${japanDateDaysAgo(-1)}T00:00:00+09:00`;
  body = await (await worker.fetch(new Request('https://example.com/api/v1/security-search?q=8953'), f.env)).json();
  assert.equal(body.items[0].annual_dividend_per_share, null);
  current.statistics_last_fetched_at = new Date().toISOString();
  current.field_status.statistics_dividendRate = 'failed';
  body = await (await worker.fetch(new Request('https://example.com/api/v1/security-search?q=8953'), f.env)).json();
  assert.equal(body.items[0].annual_dividend_per_share, null);
  current.field_status.statistics_dividendRate = 'available';
  current.dividend = { dividend_status: 'no_dividend' };
  body = await (await worker.fetch(new Request('https://example.com/api/v1/security-search?q=8953'), f.env)).json();
  assert.equal(body.items[0].annual_dividend_per_share, 0);
  assert.equal(body.items[0].dividend_status, 'no_dividend');
});

test('infrastructure funds sharing product category 013 do not receive the J-REIT fallback', async () => {
  const f = marketReadFixture('9282', 'unknown');
  f.documents.get('market/yfinance/v2/catalog/current.json').items[0].security_type = 'reit';
  const current = f.documents.get(`${f.base}/current.json`);
  current.statistics.dividendRate = 6000;
  current.statistics_last_fetched_at = new Date().toISOString();
  for (const path of ['/api/v1/security-search?q=9282', '/api/v1/live-quotes?codes=9282', '/api/v1/securities/9282']) {
    const body = await (await worker.fetch(new Request(`https://example.com${path}`), f.env)).json();
    const item = body.items?.[0] ?? body;
    assert.equal(item.annual_dividend_per_share ?? item.dividend?.annual_dps ?? null, null, path);
  }
});

test('REIT search and quotes prefer a valid issuer forecast and use Yahoo when it expires', async () => {
  const f = marketReadFixture('8984', 'unknown');
  const row = f.documents.get('market/yfinance/v2/catalog/current.json').items[0];
  row.security_type = 'reit';
  row.price = 110200;
  const current = f.documents.get(`${f.base}/current.json`);
  current.price.close = 110200;
  current.statistics.dividendRate = 6040;
  current.statistics_last_fetched_at = new Date().toISOString();
  const index = f.documents.get('market/yfinance/v2/issuer_dividends/current.json');
  index.items['8984'].forecast = { status: 'available', annual_dps_current_share_basis: 7110,
    period_end: '2099-08-31', first_period_end: '2099-02-28', fiscal_year: 2099,
    amount_basis: 'reit_two_period_forecast_including_excess_distributions' };
  index.items['8984'].forecast_status = 'available';
  const incomplete = await (await worker.fetch(new Request('https://example.com/api/v1/security-search?q=8984'), f.env)).json();
  assert.equal(incomplete.items[0].annual_dividend_per_share, 6040);
  index.items['8984'].forecast.components = [
    { period_end: '2099-02-28', reported_dps: 3500, current_share_basis_dps: 3500 },
    { period_end: '2099-08-31', reported_dps: 3610, current_share_basis_dps: 3610 },
  ];
  for (const path of ['/api/v1/security-search?q=8984', '/api/v1/live-quotes?codes=8984']) {
    const body = await (await worker.fetch(new Request(`https://example.com${path}`), f.env)).json();
    assert.equal(body.items[0].annual_dividend_per_share, 7110, path);
    assert.equal(body.items[0].yield_rate, 6.4519, path);
    assert.equal(body.items[0].dividend_period, 'forward_two_fiscal_periods_forecast', path);
  }
  const security = await (await worker.fetch(new Request('https://example.com/api/v1/securities/8984'), f.env)).json();
  assert.equal(security.dividend.dividend_period, 'forward_two_fiscal_periods_forecast');
  index.items['8984'].forecast.first_period_end = '2000-02-28';
  const body = await (await worker.fetch(new Request('https://example.com/api/v1/security-search?q=8984'), f.env)).json();
  assert.equal(body.items[0].annual_dividend_per_share, 6040);
  assert.equal(body.items[0].yield_rate, 5.4809);
});

for (const code of ['7203', '25935', '285A']) {
  test(`analysis reads each market object once and sees updates on the next request: ${code}`, async () => {
    const f = marketReadFixture(code);
    const request = () => new Request(`https://example.com/api/v1/analysis/${code}`);
    const response = await worker.fetch(request(), f.env);
    assert.equal(response.status, 200);
    const data = await response.json();
    assert.equal(data.values.per, 16);
    assert.equal(data.values.pbr, 3.2);
    for (const file of ['profile.json', 'current.json']) {
      assert.equal(f.reads.filter(key => key === `${f.base}/${file}`).length, 1);
    }
    f.documents.get(`${f.base}/current.json`).price.close = 4000;
    const updated = await (await worker.fetch(request(), f.env)).json();
    assert.equal(updated.values.per, 20);
    assert.equal(f.reads.filter(key => key === `${f.base}/current.json`).length, 2);
  });
}

test('explicit history-scan opt-out preserves all security fields except the omitted bounds', async () => {
  const full = marketReadFixture('7203', 'available', true);
  const lean = marketReadFixture('7203', 'available', true);
  const before = await (await worker.fetch(new Request('https://example.com/api/v1/securities/7203'), full.env)).json();
  const after = await (await worker.fetch(new Request('https://example.com/api/v1/securities/7203?include_history_bounds=false'), lean.env)).json();
  assert.equal(before.data_retrieval.dividend_history.stored_history_start, '1990-06-29');
  assert.equal(after.data_retrieval.dividend_history.stored_history_status, 'not_requested');
  for (const data of [before, after]) {
    for (const key of ['stored_history_status', 'stored_history_start', 'stored_history_end']) {
      delete data.data_retrieval.dividend_history[key];
    }
  }
  assert.deepEqual(after, before);
  assert.equal(full.lists.length, 2);
  assert.equal(lean.lists.length, 0);
  assert.ok(lean.reads.length < full.reads.length);
});

test('authoritative listing master excludes retired and legacy-only search codes while retaining detail states', async () => {
  const f = marketReadFixture('7203');
  const catalog = f.documents.get('market/yfinance/v2/catalog/current.json');
  catalog.listing_metadata_version = 1;
  const generation = catalog.market_data_date + '-a'.concat('a'.repeat(31));
  catalog.generation = generation;
  f.documents.set('market/yfinance/v2/manifest.json', { active_generation: generation });
  f.documents.set('market/yfinance/v2/catalog/generations/' + generation + '.json', catalog);
  catalog.listing_master = [
    { code: '7203', name: 'Current issuer name', listing_status: 'active', edinet_code: 'E00001',
      listing_checked_at: '2026-12-30T00:00:00Z', listing_source: 'Shared verified universe' },
    { code: '130A', name: 'Newly listed but no quote', listing_status: 'active' },
    { code: '4444', name: 'Removed from source', listing_status: 'inactive' },
  ];
  f.documents.set('market/irbank/v1/catalog.json', {
    securities: [{ code: '7203', name: 'Old issuer name' }, { code: '4444', name: 'Retired' },
      { code: '5555', name: 'Legacy only' }],
  });
  const fetch = async path => {
    const response = await worker.fetch(new Request('https://example.com' + path), f.env);
    assert.equal(response.status, 200, path);
    return response.json();
  };
  const active = await fetch('/api/v1/security-search?q=7203');
  assert.equal(active.items[0].name, 'Current issuer name');
  assert.equal(active.items[0].listing_status, 'active');
  assert.equal(active.items[0].edinet_code, 'E00001');
  assert.equal(f.reads.includes('market/irbank/v1/catalog.json'), false);
  for (const query of ['4444', '5555', 'Old issuer name']) {
    assert.deepEqual((await fetch('/api/v1/security-search?q=' + encodeURIComponent(query))).items, []);
  }
  const newListing = (await fetch('/api/v1/security-search?q=130A')).items[0];
  assert.equal(newListing.listing_status, 'active');
  assert.equal(newListing.quote_status, 'unavailable');
  assert.equal(newListing.price, null);
  const detail = await fetch('/api/v1/securities/4444');
  assert.equal(detail.listing_status, 'inactive');
  assert.equal(detail.market_price, null);
  assert.equal(detail.dividend_status, 'unknown');
  const legacy = await fetch('/api/v1/securities/5555');
  assert.equal(legacy.listing_status, 'unknown');
  const newDetail = await fetch('/api/v1/securities/130A');
  assert.equal(newDetail.listing_status, 'active');
  assert.equal(newDetail.quote_status, 'unavailable');
});

test('same-generation issuer quarantine blocks search, quotes, detail and historical endpoints', async () => {
  const f = marketReadFixture('7203');
  const catalog = f.documents.get('market/yfinance/v2/catalog/current.json');
  const generation = catalog.market_data_date + '-b'.concat('b'.repeat(31));
  catalog.generation = generation;
  catalog.generated_at = catalog.market_data_date + 'T07:00:00Z';
  catalog.listing_metadata_version = 1;
  catalog.listing_master = [{ code: '7203', name: 'Old issuer', listing_status: 'active', edinet_code: 'E00001' }];
  f.documents.set('market/yfinance/v2/catalog/generations/' + generation + '.json', catalog);
  const manifestKey = 'market/yfinance/v2/manifest.json';
  f.documents.set(manifestKey, { active_generation: generation, generated_at: catalog.generated_at,
    identity_review_codes: [], identity_review_revision: 'revision-one' });
  const request = path => worker.fetch(new Request('https://example.com' + path), f.env);
  assert.equal((await (await request('/api/v1/security-search?q=7203')).json()).items.length, 1);
  f.documents.set(manifestKey, { active_generation: generation, generated_at: catalog.generated_at,
    identity_review_codes: ['7203'], identity_review_revision: 'revision-two' });
  f.reads.length = 0;
  assert.equal((await (await request('/api/v1/security-search?q=7203')).json()).items.length, 0);
  assert.equal((await (await request('/api/v1/live-quotes?codes=7203')).json()).items.length, 0);
  const detail = await (await request('/api/v1/securities/7203')).json();
  assert.equal(detail.identity_status, 'review_required');
  assert.equal(detail.market_price, null);
  for (const path of ['/api/v1/financial-data/7203', '/api/v1/share-split-history?code=7203&from=2025-01-01&to=2025-12-31',
      '/api/v1/irbank/securities/7203', '/api/v1/analysis-history/7203', '/api/v1/analysis/7203']) {
    const result = await request(path);
    assert.equal(result.status, 409, path);
    assert.equal((await result.json()).identity_status, 'review_required');
  }
  const notice = await worker.fetch(new Request('https://example.com/api/v1/notification-prices', {
    method: 'POST', headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ codes: ['7203'], market_data_date: catalog.market_data_date }),
  }), f.env);
  assert.equal(notice.status, 200);
  const body = await notice.json();
  assert.deepEqual(body.items, []);
  assert.equal(body.identity_review_revision, 'revision-two');
  assert.deepEqual(body.identity_review_codes, ['7203']);
  // A missing pointer must not allow a modern compatibility mirror to revive a quarantined issuer.
  f.documents.delete(manifestKey);
  assert.equal((await request('/api/v1/security-search?q=7203')).status, 503);
  assert.equal((await request('/api/v1/financial-data/7203')).status, 503);
});
