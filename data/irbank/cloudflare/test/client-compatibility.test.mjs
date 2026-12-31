import test from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import { marketReadFixture } from './fixtures/market-read-fixture.mjs';

// Old Android clients use these v1 GET shapes and fields. Assert the actual
// Worker responses, not an alternate schema or a live service.
test('older client request shapes retain v1 quotes, single-year history and raw financial rows', async () => {
  const fixture = marketReadFixture('7203');
  const catalog = fixture.documents.get('market/yfinance/v2/catalog/current.json');
  fixture.documents.set('market/yfinance/v2/catalog/generations/2026-10-26.json', catalog);
  const originalFetch = globalThis.fetch;
  let upstream = 0;
  globalThis.fetch = async () => { upstream++; throw new Error('external provider forbidden in fixture'); };
  try {
    const get = async path => {
      const response = await worker.fetch(new Request('https://example.com' + path), fixture.env);
      assert.equal(response.status, 200, path);
      return response.json();
    };
    const quote = await get('/api/v1/live-quotes?codes=7203');
    assert.equal(quote.run_id, '2026-10-26');
    assert.equal(quote.market_data_date, '2026-10-26');
    assert.equal(quote.complete, true);
    assert.equal(quote.items[0].code, '7203');
    assert.equal(quote.items[0].price, 3200);
    assert.equal(quote.items[0].quote_date, '2026-10-26');
    assert.equal(quote.items[0].annual_dividend_per_share, 100);
    assert.equal(quote.items[0].dividend_status, 'has_dividend');
    const pinned = await get('/api/v1/live-quotes?codes=7203&run_id=2026-10-26');
    assert.deepEqual(pinned.items, quote.items);
    assert.equal(pinned.run_id, quote.run_id);

    const calendar = await get('/api/v1/dividend-months?symbols=7203.T&event_year=2025');
    const row = calendar.items[0];
    assert.equal(row.symbol, '7203.T');
    assert.deepEqual(row.months, [3, 9]);
    assert.deepEqual(row.events.map(event => ({ date: event.date, amount: event.amount })), [
      { date: '2025-03-31', amount: 40 }, { date: '2025-09-30', amount: 60 },
    ]);
    assert.equal(row.history_status, 'available');

    const financial = await get('/api/v1/financial-data/7203');
    assert.equal(financial.security.code, '7203');
    assert.equal(financial.financials.annual[0].sales, 1_000_000_000);
    assert.equal(financial.financials.annual[0].field_units.sales, 'jpy');
    assert.ok(Array.isArray(financial.dividends.records));
    assert.equal(financial.dividends.records[0].calendar_year, 2025);
    assert.equal(financial.dividends.records[0].calendar_year_distribution_per_share, 100);
    assert.equal(upstream, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});
