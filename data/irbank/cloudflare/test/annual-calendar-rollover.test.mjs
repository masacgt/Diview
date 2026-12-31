import test from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import { marketReadFixture } from './fixtures/market-read-fixture.mjs';

const record = (year, amount) => ({ calendar_year: year, calendar_year_distribution_per_share: amount });
const root = 'market/yfinance/v2';
function fixture(year, { marker, rows = [record(year - 1, 100)], raw = true } = {}) {
  const f = marketReadFixture();
  f.env.PRODUCTION_STORAGE_MODE = 'd1';
  const current = f.documents.get(`${f.base}/current.json`);
  current.dividend = { calendar_year_metrics: {
    latest_completed_year: rows.at(-1)?.calendar_year ?? null,
    status: 'available', annual_records: rows,
    ...(marker ? { completed_calendar_year: marker } : {}),
  } };
  current.updated_at = `${year}-12-30T12:00:00Z`;
  if (raw) f.documents.set(`${f.base}/dividends/${year}.json`, {
    records: [{ date: `${year}-03-31`, amount: 40 }, { date: `${year}-09-30`, amount: 60 }],
  });
  f.env.MARKET_DATA.put = async () => { throw new Error('financial read must not write'); };
  return f;
}
async function fetchFinancial(f) {
  f.reads.length = f.lists.length = 0;
  const response = await worker.fetch(new Request('https://example.com/api/v1/financial-data/7203'), f.env);
  return { status: response.status, headers: Object.fromEntries(response.headers),
    body: await response.json(), reads: [...f.reads], lists: [...f.lists] };
}
function marker(result) { return result.body.dividends.completed_calendar_year; }
function expectNoNewStorage(result) {
  assert.equal(result.status, 200);
  assert.equal(result.reads.length, 10);
  assert.equal(result.lists.length, 2);
  assert.ok(!result.lists.some(key => key.endsWith('/dividends/')));
  assert.ok(!result.reads.some(key => /\/dividends\/\d{4}\.json$/.test(key)));
  assert.equal(result.headers['cache-control'], 'private, no-store');
}

test('three successive JST New Year boundaries retain prior reported values and do not query raw partitions', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-12-31T14:59:59Z') });
  for (const year of [2026, 2027, 2028]) {
    const f = fixture(year, { marker: { year: year - 1, status: 'available' } });
    t.mock.timers.setTime(Date.parse(`${year}-12-31T14:59:59Z`));
    const before = await fetchFinancial(f);
    assert.deepEqual(marker(before), { year: year - 1, status: 'available' });
    t.mock.timers.setTime(Date.parse(`${year}-12-31T15:00:00Z`));
    const after = await fetchFinancial(f);
    assert.deepEqual(marker(after), { year, status: 'pending' });
    assert.deepEqual(after.body.dividends.records, before.body.dividends.records);
    assert.deepEqual(after.reads, before.reads);
    assert.deepEqual(after.lists, before.lists);
    expectNoNewStorage(before);
    expectNoNewStorage(after);
    // Simulate the *ordinary* collector replacing the already-required current
    // object, with no extra request or object from this Worker.
    const metrics = f.documents.get(`${f.base}/current.json`).dividend.calendar_year_metrics;
    metrics.annual_records.push(record(year, 100));
    metrics.latest_completed_year = year;
    metrics.completed_calendar_year = { year, status: 'available' };
    const published = await fetchFinancial(f);
    assert.deepEqual(marker(published), { year, status: 'available' });
    assert.deepEqual(published.body.dividends.records.map(r => r.calendar_year), [year - 1, year]);
    expectNoNewStorage(published);
  }
});

test('leap-day observations never promote the still-current year', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2028-02-29T06:00:00Z') });
  const f = fixture(2028, { marker: { year: 2027, status: 'available' } });
  const result = await fetchFinancial(f);
  assert.deepEqual(marker(result), { year: 2027, status: 'available' });
  assert.deepEqual(result.body.dividends.records.map(r => r.calendar_year), [2027]);
  expectNoNewStorage(result);
});

test('coverage absent, pending, failed, malformed or missing row never manufactures zero', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-12-31T15:00:00Z') });
  for (const [supplied, expected] of [[undefined, 'pending'], [{ year: 2026, status: 'pending' }, 'pending'],
    [{ year: 2026, status: 'unverified' }, 'unverified'], [{ year: 2026, status: 'available' }, 'unverified'],
    [{ year: 2025, status: 'available' }, 'pending']]) {
    const f = fixture(2026, { marker: supplied });
    const result = await fetchFinancial(f);
    assert.deepEqual(marker(result), { year: 2026, status: expected });
    assert.deepEqual(result.body.dividends.records.map(r => r.calendar_year), [2025]);
    expectNoNewStorage(result);
  }
});

test('old values preserved but legacy assumed-zero is not verified; explicit producer zero requires a row', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-12-31T15:00:00Z') });
  for (const [rows, supplied, expected] of [
    [[record(2025, 50), record(2026, 0)], undefined, 'unverified'],
    [[record(2025, 50), record(2026, 75)], undefined, 'unverified'],
    [[record(2025, 50), record(2026, 0)], { year: 2026, status: 'available' }, 'available'],
    [[record(2025, 50), record(2026, null)], { year: 2026, status: 'available' }, 'unverified'],
    [[record(2025, 50), record(2026, 1), record(2026, 2)], { year: 2026, status: 'available' }, 'unverified'],
  ]) {
    const result = await fetchFinancial(fixture(2026, { marker: supplied, rows }));
    assert.deepEqual(marker(result), { year: 2026, status: expected });
    assert.equal(result.body.dividends.records[0].calendar_year_distribution_per_share, 50);
    expectNoNewStorage(result);
  }
});

test('unnormalized raw fallback retains old output but missing coverage does not become verified', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-12-31T15:00:00Z') });
  const f = fixture(2026);
  f.documents.get(`${f.base}/current.json`).dividend = {};
  const result = await fetchFinancial(f);
  assert.equal(result.status, 200);
  assert.deepEqual(marker(result), { year: 2026, status: 'unverified' });
  assert.equal(result.body.dividends.records.find(r => r.calendar_year === 2026).calendar_year_distribution_per_share, 100);
  assert.equal(result.lists.filter(key => key.endsWith('/dividends/')).length, 1);
});

test('a stale normalized amount basis cannot be promoted by a producer availability marker', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-12-31T15:00:00Z') });
  const f = fixture(2026, { marker: { year: 2026, status: 'available' }, rows: [record(2026, 100)] });
  f.documents.set(`${f.base}/dividend_basis/current.json`, {
    status: 'available', generated_at: '2026-12-01T00:00:00Z', amount_verification_status: 'verified',
    records: [{ date: '2026-06-01', amount: 100, raw_amount: 100, share_adjustment_factor: 1, source_amount_basis: 'current_share_basis' }],
  });
  const result = await fetchFinancial(f);
  expectNoNewStorage(result);
  assert.equal(result.body.dividends.share_basis_status, 'unverified_incomplete_corporate_action_history');
  assert.deepEqual(result.body.dividends.records, []);
  assert.deepEqual(marker(result), { year: 2026, status: 'unverified' });
});

test('identity quarantine remains a 409 and no financial history is exposed', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-12-31T15:00:00Z') });
  const f = fixture(2026, { marker: { year: 2026, status: 'available' }, rows: [record(2026, 100)] });
  f.documents.set(`${root}/manifest.json`, { active_generation: '2026-12-30', identity_review_codes: ['7203'] });
  const result = await fetchFinancial(f);
  assert.equal(result.status, 409);
  assert.equal(result.body.error, 'issuer_identity_review_required');
  assert.equal(result.body.dividends, undefined);
  assert.equal(result.lists.length, 0);
});

test('verified normalized history may confirm the same annual amount, but cannot borrow completeness for a different sum', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-12-31T15:00:00Z') });
  for (const [verifiedAmount, status] of [[100, 'available'], [50, 'unverified']]) {
    const f = fixture(2026, { marker: { year: 2026, status: 'available' }, rows: [record(2026, 100)] });
    f.documents.set(`${f.base}/dividend_basis/current.json`, {
      status: 'available', generated_at: '2026-12-30T13:00:00Z', amount_verification_status: 'verified',
      amount_basis: 'current_share_basis_from_raw_yahoo_and_issuer_actions',
      records: [{ date: '2026-06-01', amount: verifiedAmount, raw_amount: verifiedAmount * 2,
        share_adjustment_factor: 2, source_amount_basis: 'historical_share_basis' }],
    });
    const result = await fetchFinancial(f);
    expectNoNewStorage(result);
    assert.deepEqual(marker(result), { year: 2026, status });
    assert.equal(result.body.dividends.records[0].calendar_year_distribution_per_share, verifiedAmount);
    assert.equal(result.body.dividends.amount_verification_status, 'verified');
  }
});
