import test from 'node:test';
import assert from 'node:assert/strict';
import { annualOnly, mergeShareActions, normalizeIssuerRow, applyDividendPolicy } from '../src/dividend-policy.mjs';

const today = '2026-12-31';
test('combine reverse splits and splits once across providers', () => {
  const doc = {status:'available', events:[{effective_date:'2023-10-02',ratio:1/20000000},
    {effective_date:'2024-03-15',ratio:6},{effective_date:'2025-07-27',ratio:14000000}]};
  const actions = mergeShareActions(doc,[{date:'2023-09-29',ratio:1/20000000}],today);
  assert.equal(actions.length,3);
  const row = normalizeIssuerRow({annual_dps:12},'2023-03-31',actions,today);
  assert.equal(row.annual_dps_current_share_basis,2.85714286);
  assert.equal(normalizeIssuerRow(row,'2023-03-31',actions,today),row);
  assert.equal(mergeShareActions(doc,[{date:'2024-03-15',ratio:3}],today),null);
  const payload = {issuer_dividends:{edinet_code:'E00001',records:[
    {fiscal_year:2025,period_end:'2025-03-31',annual_dps:40000000},
    {fiscal_year:2026,period_end:'2026-03-31',annual_dps:42}]},
    financials:{annual:[]},dividends:{records:[]}};
  doc.coverage = {disclosures_from:'2017-01-01',disclosures_to:'2026-11-03'};
  applyDividendPolicy(payload,doc,[],null,today);
  assert.equal(payload.issuer_dividends.annual_reference.amount,42);
  assert.equal(payload.issuer_dividends.historical_references[0].amount,2.85714286);
  assert.deepEqual(payload.dividends.records,[]);
});

test('interim is not annual and a complete pair must reconcile', () => {
  const f = {status:'available',annual_dps_current_share_basis:10,
    components:[{period:'second_quarter',reported_dps:10}]};
  assert.equal(annualOnly(f),null);
  f.components.push({period:'year_end',reported_dps:20});
  assert.equal(annualOnly(f),null);
  f.annual_dps_current_share_basis = 30;
  assert.equal(annualOnly(f),f);
});

test('unavailable newer dividend disclosure prevents an older dated supplement', () => {
  const payload = forecast_status => ({
    issuer_dividends: {edinet_code:'E03606', records:[], forecast_status, forecast:null},
    financials:{annual:[]}, dividends:{records:[]},
  });
  const genuineGap = applyDividendPolicy(payload('empty'), null, [], null, today);
  assert.equal(genuineGap.issuer_dividends.forecast.annual_dps_current_share_basis,100);
  const newerUnreadable = applyDividendPolicy(payload('unavailable'), null, [], null, today);
  assert.equal(newerUnreadable.issuer_dividends.forecast,null);
  assert.equal(newerUnreadable.issuer_dividends.forecast_status,'unavailable');
});
