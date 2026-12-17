import test from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import { marketReadFixture } from './fixtures/market-read-fixture.mjs';

const root = 'market/yfinance/v2';
const manifestKey = root + '/manifest.json';
const pubKey = root + '/publications/current.json';
const currentKey = root + '/catalog/current.json';
const day = '2026-11-18';
const nextDay = '2026-11-19';
const oldRun = day + '-' + 'a'.repeat(32);
const laterRun = nextDay + '-' + 'b'.repeat(32);
const sameDayRun = day + '-' + 'c'.repeat(32);
const catalogKey = generation => root + '/catalog/generations/' + generation + '.json';
const publishedAt = day + 'T08:00:00.000Z';
const listingPath = '/api/v1/live-quotes';
const fixtureCatalog = (generation, price) => ({
  generation, market_data_date: generation.slice(0, 10),
  generated_at: generation.slice(0, 10) + 'T07:00:00.000Z',
  items: [
    { code: '7203', name: 'Fixture', security_type: 'equity', price, quote_date: generation.slice(0,10),
      currency: 'JPY', previous_close: 900 },
    { code: '8306', name: 'Missing quote fixture', security_type: 'equity', price: 41, quote_date: '2026-11-17' }
  ]
});

function fixture({ pendingRun = laterRun, withManifest = true, corruptPointer = false, noImmutable = false,
                   advanceOnSecondRead = false, keepOldRun = false } = {}) {
  const f = marketReadFixture('7203');
  const active = keepOldRun ? sameDayRun : oldRun;
  const before = fixtureCatalog(oldRun, 1000);
  const newer = fixtureCatalog(pendingRun, 2000);
  f.documents.set(currentKey, newer);
  f.documents.set(pubKey, { generation: pendingRun, market_data_date: newer.market_data_date, last_completed_at: newer.generated_at });
  f.documents.set(catalogKey(pendingRun), newer);
  if (!noImmutable) f.documents.set(catalogKey(oldRun), before);
  if (keepOldRun) f.documents.set(catalogKey(sameDayRun), fixtureCatalog(sameDayRun, 1500));
  if (withManifest) f.documents.set(manifestKey, corruptPointer ? null : {
    active_generation: active, generated_at: publishedAt, previous_active_generations: keepOldRun ? [oldRun] : [],
  });
  f.documents.set(f.base + '/current.json', {
    price: { date: newer.market_data_date, close: 2000, change: 1000, change_percent: 100, previous_close: 1000, currency: 'JPY' },
    field_status: { price: 'available', dividend_history: 'available' }, dividend: {},
    statistics: { trailingEps: 200 }, updated_at: day + 'T09:00:00.000Z',
  });
  if (advanceOnSecondRead) {
    let seen = 0;
    const read = f.env.MARKET_DATA.get;
    f.env.MARKET_DATA.get = async key => {
      if (key === manifestKey && ++seen === 2) {
        f.documents.set(manifestKey, { active_generation: pendingRun, generated_at: nextDay + 'T08:00:00.000Z' });
      }
      return read(key);
    };
  }
  return f;
}

async function get(f, path) {
  const r = await worker.fetch(new Request('https://example.com' + path), f.env);
  assert.equal(r.status, 200, path);
  return r.json();
}

function post(f, codes = ['7203', '8306'], runId = null) {
  const body = { market_data_date: nextDay, codes };
  if (runId) body.run_id = runId;
  return worker.fetch(new Request('https://example.com/api/v1/notification-prices', {
    method: 'POST', body: JSON.stringify(body), headers: { 'Content-Type': 'application/json' },
  }), f.env);
}

for (const pendingRun of [laterRun, sameDayRun]) {
  test('rejected or interrupted collector leaves all price surfaces on committed generation ' + pendingRun, async () => {
    const f = fixture({ pendingRun });
    const full = await get(f, listingPath);
    assert.equal(full.run_id, oldRun);
    assert.equal(full.items[0].price, 1000);
    assert.equal(full.items[1].price, null);
    const targeted = await get(f, listingPath + '?run_id=' + oldRun + '&market_data_date=' + day + '&codes=7203,8306');
    assert.equal(targeted.run_id, oldRun);
    assert.equal(targeted.items[0].price, 1000);
    assert.equal(targeted.items[0].quote_date, day);
    assert.equal(targeted.items[0].previous_close, 900);
    assert.equal(targeted.items[0].currency, 'JPY');
    assert.equal(targeted.items[1].price, null);
    const detail = await get(f, '/api/v1/securities/7203');
    assert.deepEqual(detail.market_price, { close: 1000, date: day, currency: 'JPY',
      previous_close: 900, change: 100, change_percent: 11.11111111 });
    const financial = await get(f, '/api/v1/financial-data/7203');
    assert.equal(financial.market.price.close, 1000);
    const searched = await get(f, '/api/v1/security-search?q=7203');
    assert.equal(searched.items[0].price, 1000);
    const pending = await worker.fetch(new Request('https://example.com' + listingPath + '?run_id=' + pendingRun), f.env);
    assert.equal(pending.status, 409);
    assert.ok(!f.reads.includes(currentKey), 'mutable mirror not consulted');
    assert.ok(!f.reads.includes(catalogKey(pendingRun)), 'pending generation not consulted');
  });
}

test('last explicitly committed same-date generation still paginates after rollover', async () => {
  const f = fixture({ keepOldRun: true });
  const result = await get(f, listingPath + '?run_id=' + oldRun + '&limit=1');
  assert.equal(result.run_id, oldRun);
  assert.equal(result.items[0].price, 1000);
  assert.equal(result.next_cursor, '1');
  const live = await get(f, listingPath);
  assert.equal(live.run_id, sameDayRun);
  assert.equal(live.items[0].price, 1500);
});

for (const options of [{ corruptPointer:true }, { noImmutable:true }]) {
  test('present malformed pointer or missing immutable generation refuses mutable fallback ' + JSON.stringify(options), async () => {
    const f = fixture(options);
    const response = await worker.fetch(new Request('https://example.com' + listingPath + '?codes=7203'), f.env);
    assert.equal(response.status, 503);
    assert.equal((await worker.fetch(new Request('https://example.com/api/v1/securities/7203'), f.env)).status, 503);
    assert.equal((await post(f)).status, 503);
    assert.ok(!f.reads.includes(currentKey));
  });
}

test('missing historical manifest still serves genuinely legacy catalog rows and 404 for unknown codes', async () => {
  const f = fixture({ withManifest: false });
  const live = await get(f, listingPath + '?codes=7203');
  assert.equal(live.run_id, laterRun);
  assert.equal(live.items[0].price, 2000);
  const result = await worker.fetch(new Request('https://example.com/api/v1/securities/9999'), f.env);
  assert.equal(result.status, 404);
});

test('notifications use one catalog for the entire batch and old price despite advanced mutable publication metadata', async () => {
  const f = fixture();
  const r = await post(f);
  assert.equal(r.status, 200);
  assert.equal(r.headers.get('cache-control'), 'private, no-store');
  const body = await r.json();
  assert.equal(body.run_id, oldRun);
  assert.deepEqual(body.items.map(({code,price,quote_date}) => [code,price,quote_date]), [['7203',1000,day]]);
  assert.deepEqual(f.reads.filter(key=>key===catalogKey(oldRun)),[catalogKey(oldRun)]);
  assert.equal(f.reads.filter(key=>key===manifestKey).length,2);
  assert.ok(!f.reads.includes(f.base + '/current.json'));
  assert.ok(!f.reads.includes(pubKey));
});

test('notification rejects a true pointer change during a batch', async () => {
  const f = fixture({ advanceOnSecondRead: true });
  const r = await post(f);
  assert.equal(r.status, 409);
  assert.equal((await r.json()).error, 'catalog_generation_mismatch');
});
