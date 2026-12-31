import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import worker from '../src/index.js';
import { marketReadFixture } from './fixtures/market-read-fixture.mjs';
import { d1IndependentRead, runD1ScheduledAnalysis, enforceD1RateLimit } from '../src/production-d1-adapter.mjs';

test('production config explicitly keeps hourly D1/KV mode and no DO migration', () => {
  const config = fs.readFileSync(new URL('../wrangler.production.toml', import.meta.url), 'utf8');
  assert.match(config, /name = "diview-irbank"/);
  assert.match(config, /PRODUCTION_STORAGE_MODE = "d1"/);
  assert.match(config, /crons = \["17 \* \* \* \*"\]/);
  assert.doesNotMatch(config, /durable_objects|new_sqlite_classes|\*\/5 \* \* \* \*/);
  assert.match(config, /bucket_name = "diview-market-data"/);
  assert.equal(d1IndependentRead('/api/v1/security-search'), true);
  assert.equal(d1IndependentRead('/api/v1/financial-data/7203'), true);
  assert.equal(d1IndependentRead('/api/v1/analysis-history/7203'), false);
});

test('exact existing D1 limiter SQL uses counter window and no DO binding', async () => {
  const calls = [];
  const env = { DB: { prepare(sql) { return { bind(...values) { calls.push({sql,values}); return { first: async () => ({request_count: 2}) }; } }; } } };
  assert.equal(await enforceD1RateLimit(env, 'rl:fixture', 60, 1, '2026-12-31T00:00:00Z'), false);
  assert.match(calls[0].sql, /INSERT INTO api_request_log/);
  assert.match(calls[0].sql, /ON CONFLICT\(bucket_key\)/);
  assert.deepEqual(calls[0].values, ['rl:fixture', '2026-12-31T00:00:00Z', '2026-12-31T00:00:00Z', 60, '2026-12-31T00:00:00Z', 60]);
});

function productionFixture() {
  const f = marketReadFixture('7203');
  f.env.PRODUCTION_STORAGE_MODE = 'd1';
  delete f.env.RATE_LIMITER;
  f.env.APP_DEFINITIONS = {get: async key => key === 'backend-config:v1' ? '{}' : '{"version":1}'};
  const queries = [];
  f.env.DB = { prepare(sql) {
    queries.push(sql);
    const execute = {
      bind: () => execute,
      first: async () => ({request_count: 1}),
      all: async () => ({results: sql.includes('stock_analysis_history') ? [{observed_at:'2026-12-30', anomaly_flags_json:'[]', metrics_json:'{}', analysis_json:'{}'}] : []}),
      run: async () => ({}),
    };
    return execute;
  }};
  return {f, queries};
}

test('public search remains D1-independent, history uses D1 and blocks identity review', async () => {
  const {f, queries} = productionFixture();
  const req = path => worker.fetch(new Request('https://example.com'+path), f.env);
  const search = await req('/api/v1/security-search?q=7203');
  assert.equal(search.status, 200);
  assert.equal((await search.json()).items.length, 1);
  assert.equal(queries.length, 0, 'search must not introduce D1 counter writes');
  const history = await req('/api/v1/analysis-history/7203');
  assert.equal(history.status, 200);
  assert.equal((await history.json()).items.length, 1);
  assert.ok(queries.some(sql => sql.includes('FROM stock_analysis_history')));
  assert.ok(queries.some(sql => sql.includes('INSERT INTO api_request_log')));
  const catalog = f.documents.get('market/yfinance/v2/catalog/current.json');
  // Valid committed marker; current quarantine is authoritative even though history remains in D1.
  f.documents.set('market/yfinance/v2/manifest.json', {active_generation: catalog.market_data_date + '-' + 'c'.repeat(32),
    identity_review_codes:['7203'], identity_review_revision:'quarantine'});
  queries.length = 0;
  const blocked = await req('/api/v1/analysis-history/7203');
  assert.equal(blocked.status,409);
  assert.equal((await blocked.json()).identity_status,'review_required');
  assert.equal(queries.some(sql => sql.includes('FROM stock_analysis_history')),false);
});

test('scheduled D1 adapter preserves state/history/log and excludes review or absent-master rows', async () => {
  const queries=[], batches=[], processed=[];
  const rows=[
    {security_code:'72030',security_code_display:'7203',name:'Existing'},
    {security_code:'44440',security_code_display:'4444',name:'Blocked'},
    {security_code:'55550',security_code_display:'5555',name:'Unknown'},
  ];
  const env={DB:{
    prepare(sql){
      queries.push(sql);
      const op={bind:()=>op,first:async()=>null,all:async()=>({results:sql.includes('FROM securities')?rows:[]}),
        run:async()=>({meta:{last_row_id:1}})};
      return op;
    },batch:async values=>{batches.push(values);}
  },MARKET_DATA:{head:async()=>({etag:'meta'}),put:()=>{throw Error('D1 production analysis must never mutate R2');}}};
  const catalog={generation:'same',identity_review_revision:'rev',items:[],
    listing_master:[{code:'7203',name:'Current name',listing_status:'active'},{code:'4444',listing_status:'active'}]};
  const result=await runD1ScheduledAnalysis(env,{
    concurrency:4,loadDefinitions:async()=>({stockDefs:{version:1},watchDefs:{version:1}}),backendConfig:async()=>({}),
    readManifest:async()=>({value:{active_generation:'same',identity_review_revision:'rev'}}),
    manifestActiveGeneration:m=>m.value.active_generation,readCatalog:async()=>catalog,identityReviewCodes:()=>new Set(['4444']),listingMasterMap:c=>new Map(c.listing_master.map(x=>[x.code,x])),
    normalizeCode:x=>x,committedDate:()=>null,
    loadInput:async(_env,security)=>{processed.push(security.security_code_display);return{};},
    buildSnapshot:async()=>({observed_at:'2026-12-31',market_date:'2026-12-30',definition_version:1,
      analysis:{overall_score:5,overall_grade:'A'},anomalies:[],values:{},buy_zone_ratio:null}),
  });
  assert.deepEqual(processed,['7203']);
  assert.equal(result.processed,1);
  assert.equal(result.failed,0);
  assert.equal(result.source_tag_advanced,true);
  assert.equal(batches.length,1);
  assert.ok(queries.some(sql=>sql.includes('INSERT INTO stock_analysis_history')));
  assert.ok(queries.some(sql=>sql.includes('INSERT INTO stock_analysis_state')));
  assert.ok(queries.some(sql=>sql.includes('INSERT INTO backend_state')));
  assert.ok(queries.some(sql=>sql.includes('DELETE FROM api_request_log')));
  assert.ok(queries.some(sql=>sql.includes('UPDATE scheduled_run_log')));
});

test('production hourly handler schedules existing analysis and support maintenance only', async () => {
  const {f,queries} = productionFixture();
  const pending = [];
  const ctx = {waitUntil(task){pending.push(Promise.resolve(task));}};
  await worker.scheduled({cron:'17 * * * *'},f.env,ctx);
  assert.equal(pending.length,3);
  await Promise.all(pending);
  assert.ok(queries.some(sql=>sql.includes('DELETE FROM support_feedback')));
  assert.ok(queries.some(sql=>sql.includes('INSERT INTO scheduled_run_log')));
  queries.length=0;
  pending.length=0;
  await worker.scheduled({cron:'*/5 * * * *'},f.env,ctx);
  assert.equal(pending.length,0);
  assert.equal(queries.length,0);
});

test('confirmed inactive D1 history is retained but never recomputed as current analysis', async () => {
  const {f,queries}=productionFixture();
  const catalog=f.documents.get('market/yfinance/v2/catalog/current.json');
  const generation=catalog.market_data_date + '-' + 'c'.repeat(32);
  catalog.generation=generation;
  catalog.listing_metadata_version=1;
  catalog.listing_master=[{code:'7203',name:'Old issuer',listing_status:'inactive'}];
  f.documents.set('market/yfinance/v2/catalog/generations/'+generation+'.json',catalog);
  f.documents.set('market/yfinance/v2/manifest.json',{active_generation:generation,identity_review_codes:[]});
  const response=await worker.fetch(new Request('https://example.com/api/v1/analysis/7203'),f.env);
  assert.equal(response.status,409);
  assert.equal((await response.json()).listing_status,'inactive');
  assert.equal(queries.some(sql=>sql.includes('FROM securities')),false);
  const history=await worker.fetch(new Request('https://example.com/api/v1/analysis-history/7203'),f.env);
  assert.equal(history.status,200);
  assert.equal((await history.json()).items.length,1);
});

test('production adapter reads legacy committed generation without schema3 or DO', async () => {
  const {f,queries}=productionFixture();
  const catalog=f.documents.get('market/yfinance/v2/catalog/current.json');
  const generation='2026-12-30-596ff74e159e4210b86f8d8f55a32f2e';
  catalog.generation=generation;
  catalog.market_data_date='2026-12-30';
  catalog.items[0].quote_date='2026-12-30';
  f.documents.set('market/yfinance/v2/catalog/generations/'+generation+'.json',catalog);
  f.documents.set('market/yfinance/v2/manifest.json',{schema_version:1,active_generation:generation,security_count:4616});
  const response=await worker.fetch(new Request('https://example.com/api/v1/live-quotes?codes=7203'),f.env);
  assert.equal(response.status,200);
  const body=await response.json();
  assert.equal(body.run_id,generation);
  assert.equal(body.items.length,1);
  assert.equal(queries.length,0);
});
