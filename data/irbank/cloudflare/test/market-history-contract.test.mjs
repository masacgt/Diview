import test from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import { marketReadFixture } from './fixtures/market-read-fixture.mjs';

const root = 'market/yfinance/v2';
const base = root + '/securities/7203.T';
const configKey = 'definitions/v1/backend-config%3Av1/current.json';
const publicationReads = [configKey, root + '/manifest.json', root + '/catalog/current.json'];
const headers = {
  'access-control-allow-headers': 'Content-Type, Range, X-Admin-Secret',
  'access-control-allow-methods': 'GET, HEAD, POST, PUT, DELETE, OPTIONS',
  'access-control-allow-origin': '*',
  'access-control-expose-headers': 'Accept-Ranges, Content-Length, Content-Range, ETag, Last-Modified',
  'access-control-max-age': '86400',
  'cache-control': 'private, no-store',
  'content-type': 'application/json; charset=utf-8',
};

function fixture() {
  const f = marketReadFixture();
  f.documents.set(base + '/splits/2025.json', { records: [{ date: '2025-01-01', ratio: 2 }] });
  f.documents.set(base + '/prices/monthly/2025.json', {
    points: [{ month: '2025-12', date: '2025-12-30', close: 2800 }],
  });
  f.documents.set(base + '/prices/monthly/2026.json', {
    points: [{ month: '2026-10', date: '2026-10-30', close: 3500, verification_status: 'verified' }],
  });
  f.env.MARKET_DATA.put = () => assert.fail('history reads must not write to R2');
  return f;
}

async function assertExchange(path, { status, body, reads, method = 'GET' }) {
  const f = fixture();
  const response = await worker.fetch(new Request('https://example.com' + path, { method }), f.env);
  assert.equal(response.status, status);
  assert.deepEqual(Object.fromEntries(response.headers), headers);
  assert.deepEqual(await response.json(), body);
  assert.deepEqual(f.reads, reads);
  assert.deepEqual(f.lists, []);
}

test('dividend history preserves v1 shape, JST date, and targeted R2 reads', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-10-26T15:00:00Z') });
  const amountBasis = 'yfinance_split_adjusted_assumption';
  await assertExchange('/api/v1/dividend-months?symbols=7203.T&event_year=2025', {
    status: 200,
    body: {
      as_of: '2026-10-27',
      lookback_days: 365,
      rights_dates_generated_at: null,
      items: [{
        symbol: '7203.T',
        history_status: 'available',
        verified_event_years: [2025],
        amount_basis: amountBasis,
        months: [3, 9],
        events: [['2025-03-31', 40], ['2025-09-30', 60]].map(([date, amount]) => ({
          date, amount, amount_basis: amountBasis, row_repaired_by_yfinance: false,
          final_rights_date: null, record_date: null,
        })),
        upcoming_event: null,
      }],
    },
    reads: [...publicationReads, root + '/derived/rights_dates/current.json',
      base + '/dividends/2025.json', base + '/dividend_basis/current.json', base + '/current.json'],
  });
});

test('split history preserves v1 shape and targeted R2 reads', async () => {
  await assertExchange('/api/v1/share-split-history?code=7203&from=2025-01-01&to=2025-12-31', {
    status: 200,
    body: { code: '7203', history_status: 'available', events: [{ date: '2025-01-01', ratio: 2 }] },
    reads: [...publicationReads, base + '/splits/2025.json',
      'market/irbank/v1/events/share-splits/7203.json', base + '/current.json'],
  });
});

test('monthly price history keeps the published date boundary and bounded reads', async () => {
  await assertExchange('/api/v1/monthly-price-history?codes=7203&months=2025-12,2026-10', {
    status: 200,
    body: {
      items: [{ code: '7203', prices: [{ month: '2025-12', date: '2025-12-30', close: 2800 }] }],
      requested_months: ['2025-12', '2026-10'],
    },
    reads: [...publicationReads, root + '/archive/prices/monthly/7203.T/2025.json',
      base + '/prices/monthly/2025.json', root + '/archive/prices/monthly/7203.T/2026.json',
      base + '/prices/monthly/2026.json'],
  });
});

test('history methods and invalid queries stop before market reads', async () => {
  const route = '/api/v1/monthly-price-history?codes=7203&months=invalid';
  await assertExchange(route, { status: 400, body: { error: 'invalid_request' }, reads: [configKey] });
  await assertExchange(route, {
    method: 'POST', status: 405, body: { error: 'method_not_allowed' }, reads: [configKey],
  });
});
