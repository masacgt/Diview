// Ordinary shares only. Ratios are new shares per old share. Never divide
// Yahoo adjusted distributions, or a previously normalized amount, a second time.
const day = value => typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value)
  && Number.isFinite(Date.parse(value)) && new Date(value).toISOString().slice(0,10) === value;
const money = x => Number.isFinite(x) && x >= 0;
const near = (a,b) => Math.abs(a-b) <= Math.max(a,b) * 1e-6;
const yen = n => Number(n.toFixed(8));

export function annualOnly(forecast) {
  if (!forecast || forecast.status !== 'available' || !money(forecast.annual_dps_current_share_basis)) return null;
  const rows = forecast.components || [];
  if (!Array.isArray(rows)) return null;
  if (forecast.amount_basis === 'reit_two_period_forecast_including_excess_distributions')
    return rows.length === 2 && day(forecast.first_period_end) && forecast.first_period_end < forecast.period_end ? forecast : null;
  const periods = rows.map(row => row?.period);
  if (!periods.length) return (!forecast.amount_basis && !forecast.components) || forecast.amount_basis === 'irbank_forecast_current_share_basis' ? forecast : null;
  if (periods.includes('annual')) return forecast;
  if (periods.length !== 2 || !periods.includes('second_quarter') || !periods.includes('year_end')) return null;
  const amounts = rows.map(row => row.current_share_basis_dps ?? row.reported_dps);
  return amounts.every(money) && Math.abs(amounts[0]+amounts[1]-forecast.annual_dps_current_share_basis) < 0.011 ? forecast : null;
}

export function mergeShareActions(issuer, yahoo, asOf) {
  if (!day(asOf) || issuer?.errors?.length || issuer?.coverage?.conflicting_dates?.length ||
      (issuer && issuer.status !== 'available' && issuer.status !== 'empty')) return null;
  const events = [];
  for (const row of [...(issuer?.events || []), ...yahoo]) {
    const date = row.effective_date || row.date;
    const ratio = row.ratio;
    if (!day(date) || !Number.isFinite(ratio) || ratio <= 0) return null;
    if (date > asOf || ratio === 1) continue;
    if (events.some(e => e.date === date && !near(e.ratio,ratio))) return null;
    // Providers may use the ex-date instead of the issuer's effective date.
    if (events.some(e => near(e.ratio,ratio) && (e.date === date ||
        (e.issuer && !row.effective_date && Math.abs(Date.parse(e.date)-Date.parse(date)) <= 7*86400000)))) continue;
    events.push({date,ratio,issuer:!!row.effective_date});
  }
  return events.sort((a,b) => a.date.localeCompare(b.date));
}

function periodEnd(row, periods) {
  if (day(row.period_end)) return row.period_end;
  const matches = new Set(periods.map(p => p.period_end).filter(d => day(d) && +d.slice(0,4) === row.fiscal_year));
  return matches.size === 1 ? [...matches][0] : null;
}

export function normalizeIssuerRow(row, end, actions, asOf) {
  if (!end || end > asOf || !money(row.annual_dps) || money(row.annual_dps_current_share_basis)) return row;
  const later = actions.filter(a => a.date > end && a.date <= asOf);
  if (!later.length) return row;
  const factor = later.reduce((f,a) => f*a.ratio,1);
  const value = row.annual_dps/factor;
  if (!money(value) || !Number.isFinite(factor) || factor <= 0) return row;
  return {...row, annual_dps_current_share_basis:yen(value), share_adjustment_factor:factor,
    share_basis_period_end:end, share_basis_as_of:asOf, share_basis_status:'normalized_from_reported',
    field_units:{...row.field_units,annual_dps_current_share_basis:'jpy_per_share'}};
}

// Dated, issuer-published supplements for gaps in the imported feed.
// Values are in shares outstanding at disclosure. Never override a revision.
const disclosures = [
  {issuer:'E03606', date:'2026-11-13', end:'2027-03-31', annual:100,
    url:'https://www.mufg.jp/dam/pressrelease/2026/pdf/news-20261113-001_ja.pdf'},
  {issuer:'E03614', date:'2026-11-13', end:'2027-03-31', annual:100,
    url:'https://www.smfg.co.jp/news/pdf/j20261113_01.pdf'},
  {issuer:'E24050', date:'2026-11-11', end:'2027-03-31', annual:38,
    url:'https://www.hd.eneos.co.jp/news/release_information/upload/20261111_03_01_mr02.pdf'},
  {issuer:'E03530', date:'2026-11-13', end:'2027-03-31', minimum:42,
    url:'https://corp.sbishinseibank.co.jp/ja/ir/stock/dividend.html'},
];

export function applyDividendPolicy(payload, doc, splitRows, basis, asOf) {
  const issuer = payload.issuer_dividends;
  if (!issuer) return payload;
  const fc = annualOnly(issuer.forecast);
  issuer.forecast = fc && day(fc.period_end) && fc.period_end >= asOf ? fc : null;
  if (!issuer.forecast && issuer.forecast_status === 'available') issuer.forecast_status = 'unavailable';
  if (!/^E\d{5}$/.test(issuer.edinet_code || '')) return payload;
  const actions = mergeShareActions(doc,splitRows,asOf);
  const periods = payload.financials.annual;
  const history = payload.dividends;
  const from = doc?.coverage?.disclosures_from;
  const covered = day(from) && day(doc?.coverage?.disclosures_to) && doc.coverage.disclosures_to >= from;
  const extra = actions?.some(a => a.issuer && !splitRows.some(s => near(s.ratio,a.ratio)
    && Math.abs(Date.parse(s.date)-Date.parse(a.date)) <= 7*86400000));
  if (actions === null || (extra && !covered)) {
    history.share_basis_status = issuer.share_basis_status = 'unverified_incomplete_corporate_action_history';
    return payload;
  }
  const supplement = disclosures.find(d => d.issuer === issuer.edinet_code && d.date <= asOf && asOf <= d.end &&
    !actions.some(a => a.date > d.date) && !issuer.forecast &&
    ['empty','not_requested'].includes(issuer.forecast_status) &&
    (!issuer.forecast_disclosed_at || issuer.forecast_disclosed_at < d.date));
  if (money(supplement?.annual)) {
    issuer.forecast_status = 'available';
    issuer.forecast = {status:'available',period_end:supplement.end,fiscal_year:+supplement.end.slice(0,4),
      amount_basis:'issuer_disclosure_current_share_basis',annual_dps_current_share_basis:supplement.annual,
      field_units:{annual_dps_current_share_basis:'jpy_per_share'},
      disclosed_at:supplement.date,source_refs:[{url:supplement.url}],
      components:[{period:'annual',current_share_basis_dps:supplement.annual}]};
  }
  const records = issuer.records.map(row => {
    const end = periodEnd(row,periods);
    if (extra && (!end || end < from)) return {...row, excluded_from_comparison:true};
    return normalizeIssuerRow(row,end,actions,asOf);
  });
  issuer.records = records;
  const latest = records.at(-1);
  if (latest && (issuer.latest_actual == null || issuer.latest_actual.fiscal_year === latest.fiscal_year))
    issuer.latest_actual = latest;
  if (extra) {
    // A verified raw event is reusable across quote updates. Reapply all later
    // actions, including newly observed splits. Do not invent calendar events.
    const totals = new Map();
    const known = new Set();
    if (basis?.status === 'available') for (const r of basis.records || []) {
      if (!day(r.date) || r.date < from || r.date > asOf || !money(r.raw_amount)) continue;
      const key = r.date+':'+r.raw_amount;
      if (known.has(key)) continue;
      known.add(key);
      const year = +r.date.slice(0,4);
      const factor = actions.filter(a=>a.date>r.date).reduce((f,a)=>f*a.ratio,1);
      if (factor > 0 && Number.isFinite(factor)) totals.set(year,(totals.get(year)||0)+r.raw_amount/factor);
    }
    const affected = actions.filter(a=>a.issuer).at(-1)?.date;
    const rows = history.records.filter(r=>r.calendar_year > +affected.slice(0,4));
    for (const [year,total] of totals) {
      if (year > +affected.slice(0,4) || year >= +asOf.slice(0,4)) continue;
      rows.push({calendar_year:year,calendar_year_distribution_per_share:yen(total),
        amount_basis:'current_share_basis_from_raw_yahoo_and_issuer_actions',
        field_units:{calendar_year_distribution_per_share:'jpy_per_share'}});
    }
    history.records = rows.sort((a,b)=>a.calendar_year-b.calendar_year);
    history.share_basis_status = issuer.share_basis_status = 'reconciled_issuer_and_market_actions';
    history.consecutive_dividend_increase_years = history.no_cut_years = null;
    history.metrics_status = 'not_calculated';
    // No calendar data during a delisting. Supply comparable fiscal results
    // separately so the UI can explicitly label any estimates in totals.
    issuer.historical_references = records.filter(r => !r.excluded_from_comparison &&
      money(r.annual_dps_current_share_basis) && !rows.some(v=>v.calendar_year === r.fiscal_year) &&
      records.filter(v=>v.fiscal_year===r.fiscal_year).length===1)
      .map(r=>({year:r.fiscal_year,amount:r.annual_dps_current_share_basis,unit:'jpy_per_share'}));
  }
  if (!issuer.forecast && latest && !latest.excluded_from_comparison &&
      records.filter(r=>r.fiscal_year===latest.fiscal_year).length===1) {
    const end = periodEnd(latest,periods);
    const amount = latest.annual_dps_current_share_basis ?? latest.annual_dps_adjusted ?? latest.annual_dps;
    if (end && end <= asOf && Date.parse(asOf)-Date.parse(end) < 548*86400000 && money(amount)) {
      issuer.annual_reference = {year:latest.fiscal_year, amount, unit:'jpy_per_share',period_end:end};
      if (money(supplement?.minimum)) {
        issuer.annual_reference.target_minimum = supplement.minimum;
        issuer.annual_reference.target_source = supplement.url;
      }
    }
  }
  return payload;
}
