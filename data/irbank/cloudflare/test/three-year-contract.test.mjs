import test from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import { marketReadFixture } from './fixtures/market-read-fixture.mjs';

// One changing synthetic security and one R2 namespace for 36 virtual months.
// A fixture supplies upstream facts, not an alternate implementation of serving policy.
test('2027–2029 virtual issuer timeline: fiscal shift, split, outage, delisting and code reuse', async t => {
  const code = '1301', symbol = code + '.T', root = 'market/yfinance/v2';
  const f = marketReadFixture(code), { documents, env, base } = f;
  const manifestKey = root + '/manifest.json';
  const overviewKey = 'market/irbank/v1/securities/' + code + '/overview.json';
  const actionsKey = 'market/irbank/v1/events/share-splits/' + code + '.json';
  const period = (year, month) => {
    const end = month === '03' ? '03-31' : '09-30';
    documents.set(base + '/financials/' + year + '-' + end + '.json', {
      annual: { fiscal_year: year + '/' + month, period_end: year + '-' + end },
    });
  };
  const issuer = records => documents.set(overviewKey, { dividends: { records } });
  const actual = (year, month, amount) => ({ fiscal_year: year + '/' + month, annual_dps: amount });
  const publish = (day, status = 'active', identity = 'verified', edinet = 'E00001') => {
    const generation = day + '-' + String(day.replaceAll('-', '')).padEnd(32, 'a');
    const listing = { code, name: 'Synthetic issuer', listing_status: status, edinet_code: edinet };
    const catalog = { generation, market_data_date: day, generated_at: day + 'T09:00:00Z',
      listing_metadata_version: 1, listing_master: [listing],
      // Deliberately retain stale quote even when issuer is not tradable.
      items: [{ code, name: listing.name, price: 3200, quote_date: day }] };
    documents.set(root + '/catalog/current.json', catalog);
    documents.set(root + '/catalog/generations/' + generation + '.json', catalog);
    documents.set(manifestKey, { active_generation: generation, generated_at: catalog.generated_at,
      identity_review_codes: identity === 'review' ? [code] : [],
      identity_pending_codes: identity === 'pending' ? [code] : [],
      identity_review_revision: day + ':' + identity });
    documents.set(base + '/current.json', { price: { close: 3200, date: day, currency: 'JPY' },
      dividend: {}, field_status: { dividend_history: 'available' } });
  };
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => { throw new Error('Live provider forbidden'); };
  const get = async (path, expected = 200) => {
    const r = await worker.fetch(new Request('https://example.com' + path), env);
    assert.equal(r.status, expected, path);
    return r.json();
  };
  const finance = () => get('/api/v1/financial-data/' + code);
  const detail = () => get('/api/v1/securities/' + code);
  const quotes = () => get('/api/v1/live-quotes?codes=' + code);
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2027-01-04T09:00:00+09:00') });
  try {
    for (let monthIndex = 0; monthIndex < 36; monthIndex++) {
      const year = 2027 + Math.floor(monthIndex / 12);
      const month = String(monthIndex % 12 + 1).padStart(2, '0');
      const day = year + '-' + month + '-15';
      t.mock.timers.setTime(new Date(day + 'T18:00:00+09:00').getTime());
      if (monthIndex === 0) {
        period(2026, '03'); issuer([actual(2026, '03', 100)]);
      }
      if (monthIndex === 9) {
        period(2027, '03'); period(2027, '09');
        issuer([actual(2026, '03', 100), actual(2027, '03', 100), actual(2027, '09', 40)]);
      }
      if (monthIndex === 15) {
        period(2028, '03');
        issuer([actual(2026, '03', 100), actual(2027, '03', 100), actual(2027, '09', 40), actual(2028, '03', 0)]);
      }
      if (monthIndex >= 9) documents.set(actionsKey, { status: 'available', errors: [],
        coverage: { disclosures_from: '2020-01-01', disclosures_to: day },
        events: [{ effective_date: '2027-05-01', ratio: 2 }, { effective_date: '2027-05-01', ratio: 2 }] });
      let listing = 'active', identity = 'verified';
      if (monthIndex === 26) listing = 'inactive';
      if (monthIndex === 27) identity = 'pending';
      if (monthIndex >= 30) identity = 'review';
      publish(day, listing, identity, monthIndex >= 30 ? 'E00002' : 'E00001');
      if (monthIndex === 22) {
        // Missing period evidence must not present an entire year as zero.
        const previous = documents.get(overviewKey);
        documents.delete(overviewKey);
        const partial = await finance();
        assert.deepEqual(partial.issuer_dividends.confirmed_no_dividend_fiscal_years, []);
        documents.set(overviewKey, previous);
        continue;
      }
      if (monthIndex === 20) {
        // A broken generation pointer must not fall back to compatibility mirror.
        documents.delete(manifestKey);
        await get('/api/v1/financial-data/' + code, 503);
        continue;
      }
      if (identity !== 'verified') {
        assert.deepEqual((await quotes()).items, []);
        assert.equal((await detail()).market_price, null);
        await get('/api/v1/financial-data/' + code, 409);
        continue;
      }
      if (listing === 'inactive') {
        assert.equal((await detail()).listing_status, 'inactive');
        assert.equal((await detail()).market_price, null);
        continue;
      }
      assert.equal((await quotes()).items[0].price, 3200);
      const financial = await finance();
      const rows = financial.issuer_dividends.records;
      if (monthIndex >= 9) {
        assert.equal(rows.find(r => r.fiscal_period === '2027-03').annual_dps_current_share_basis, 50);
        const irregular = rows.find(r => r.fiscal_period === '2027-09');
        assert.equal(irregular.annual_dps, 40);
        assert.equal(Object.hasOwn(irregular, 'annual_dps_current_share_basis'), false);
      }
      assert.deepEqual(financial.issuer_dividends.confirmed_no_dividend_fiscal_years.map(r => r.fiscal_year),
        monthIndex >= 15 ? [2028] : []);
    }
    // Serving and quarantine cannot erase the historical source records.
    assert.equal(documents.get(overviewKey).dividends.records.length, 4);
  } finally {
    globalThis.fetch = originalFetch;
    t.mock.timers.reset();
  }
});
