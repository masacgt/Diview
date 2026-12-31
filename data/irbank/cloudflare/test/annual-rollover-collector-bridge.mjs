// Manual offline bridge: exact producer-object strings -> actual Worker financial API.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import worker from '../src/index.js';
import { marketReadFixture } from './fixtures/market-read-fixture.mjs';

test('collector bytes cross the financial route with a frozen JST clock', async t => {
  const input = process.env.DIVIEW_ROLLOVER_R2_FIXTURE;
  const output = process.env.DIVIEW_ROLLOVER_WORKER_FIXTURE;
  assert.ok(input && output, 'explicit offline fixture paths required');
  const { snapshots } = JSON.parse(readFileSync(input, 'utf8'));
  assert.equal(snapshots.length, 9);
  const responses = [];
  t.mock.timers.enable({ apis: ['Date'], now: new Date(snapshots[0].utc) });
  for (const snapshot of snapshots) {
    t.mock.timers.setTime(Date.parse(snapshot.utc));
    const f = marketReadFixture(snapshot.code);
    f.documents.clear(); // NO hand-seeded market data from the Worker test factory.
    for (const [key, raw] of Object.entries(snapshot.documents)) {
      f.documents.set(key, JSON.parse(raw));
    }
    f.env.PRODUCTION_STORAGE_MODE = 'd1';
    // Read exact collector object payload strings, not a reserialized approximation.
    f.env.MARKET_DATA.get = async key => {
      f.reads.push(key);
      const raw = snapshot.documents[key];
      return raw === undefined ? null : {
        etag: 'fixture:' + key,
        json: async () => JSON.parse(raw),
        text: async () => raw,
      };
    };
    f.env.MARKET_DATA.put = () => assert.fail('financial route must not write market data');
    const response = await worker.fetch(new Request('https://example.com/api/v1/financial-data/' + snapshot.code), f.env);
    const raw = await response.text();
    assert.equal(response.status, 200, raw);
    const body = JSON.parse(raw);
    assert.equal(body.security.code, snapshot.code);
    const expectedYear = snapshot.stage === 'before_midnight' ? snapshot.year - 1 : snapshot.year;
    const marker = body.dividends?.completed_calendar_year;
    assert.equal(marker?.year, expectedYear, snapshot.utc);
    if (snapshot.stage === 'before_midnight') {
      assert.ok(!body.dividends.records.some(row => row.calendar_year === snapshot.year), snapshot.utc);
    } else if (snapshot.stage === 'after_midnight_before_publication') {
      assert.notEqual(marker.status, 'available', snapshot.utc);
      assert.ok(!body.dividends.records.some(row => row.calendar_year === snapshot.year && row.calendar_year_distribution_per_share === 0),
        'no missing year may be fabricated as zero');
    } else if (snapshot.stage === 'after_publication') {
      assert.equal(marker.status, 'available', snapshot.utc);
      const record = body.dividends.records.find(row => row.calendar_year === snapshot.year);
      assert.ok(record, snapshot.utc);
      // Existing full collector's synthetic chart emits March/September 20 each.
      assert.equal(record.calendar_year_distribution_per_share, 40, snapshot.utc);
    }
    responses.push({ year: snapshot.year, stage: snapshot.stage, utc: snapshot.utc,
      code: snapshot.code, response: raw });
  }
  writeFileSync(output, JSON.stringify({ responses }), 'utf8');
});

