import { finiteNumber, isValidDividendEventDate } from './market-values.mjs';

export function yfinanceCalendarYearDividends(events, amountBasis = 'yfinance_split_adjusted_assumption') {
  if (!Array.isArray(events)) return { records: [], status: 'not_fetched' };
  const currentYear = Number(new Intl.DateTimeFormat('en', {
    timeZone: 'Asia/Tokyo', year: 'numeric'
  }).format(new Date()));
  const yearly = new Map();
  const seenEvents = new Set();
  for (const event of events) {
    const date = typeof event?.date === 'string' ? event.date : '';
    const year = Number(date.slice(0, 4));
    const amount = finiteNumber(event?.amount);
    const parsedDate = /^\d{4}-\d{2}-\d{2}$/.test(date) ? new Date(`${date}T00:00:00.000Z`) : null;
    if (!parsedDate || !Number.isFinite(parsedDate.getTime()) || parsedDate.toISOString().slice(0, 10) !== date || !Number.isInteger(year)
      || year < 1900 || year >= currentYear || amount == null || amount <= 0) continue;
    const eventKey = `${date}:${amount}`;
    if (seenEvents.has(eventKey)) continue;
    seenEvents.add(eventKey);
    yearly.set(year, (yearly.get(year) || 0) + amount);
  }
  const records = [...yearly.entries()].sort(([a], [b]) => a - b)
    .map(([calendar_year, amount]) => ({
      calendar_year,
      calendar_year_distribution_per_share: amount,
      amount_basis: amountBasis,
    }));
  return {
    records,
    status: records.length ? 'available' : 'empty',
    amount_basis: amountBasis,
  };
}

export function calendarYearDividendTrend(records) {
  const observed = (Array.isArray(records) ? records : [])
    .map(row => ({
      year: finiteNumber(row?.calendar_year),
      amount: finiteNumber(row?.calendar_year_distribution_per_share),
    }))
    .filter(row => Number.isInteger(row.year) && row.amount !== null && row.amount >= 0)
    .sort((a, b) => a.year - b.year);
  const latest = observed.at(-1);
  const prior = observed.at(-2);
  const currentYear = Number(new Intl.DateTimeFormat('en', {
    timeZone: 'Asia/Tokyo', year: 'numeric'
  }).format(new Date()));
  if (!latest || !prior || latest.year !== currentYear - 1 || prior.year !== latest.year - 1) {
    return { latest_completed_year: latest?.year ?? null, consecutive_increase_years: null, no_cut_years: null,
      status: 'insufficient_history' };
  }
  let increases = 0;
  let noCuts = 0;
  for (let index = observed.length - 1; index > 0; index -= 1) {
    const current = observed[index];
    const previous = observed[index - 1];
    if (previous.year !== current.year - 1 || current.amount <= previous.amount) break;
    increases += 1;
  }
  for (let index = observed.length - 1; index > 0; index -= 1) {
    const current = observed[index];
    const previous = observed[index - 1];
    if (previous.year !== current.year - 1 || current.amount < previous.amount) break;
    noCuts += 1;
  }
  return { latest_completed_year: latest.year, consecutive_increase_years: increases, no_cut_years: noCuts,
    status: 'available' };
}

// The current year's estimate becomes a completed calendar year at JST
// midnight, independently of the collector's next market session. A completed
// year is not proof that the entire year's distribution history was collected.
// Keep existing legacy records and all older history; expose an additive
// status so clients can distinguish an uncollected year from zero distributions.
export function completedCalendarYearStatus(history, sourceMetrics, asOfDate) {
  const year = Number(asOfDate.slice(0, 4)) - 1;
  const result = status => ({ year, status });
  const producer = sourceMetrics?.completed_calendar_year;
  const producerCurrent = producer?.year === year;
  const rowsForYear = rows => (Array.isArray(rows) ? rows : []).filter(row => row?.calendar_year === year);
  const returned = rowsForYear(history?.records);
  const stored = rowsForYear(sourceMetrics?.annual_records);
  const amount = row => finiteNumber(row?.calendar_year_distribution_per_share);
  if (history?.share_basis_status === 'unverified_incomplete_corporate_action_history'
      || (history?.share_basis_status === 'verified_from_issuer_actions'
          && history?.amount_verification_status !== 'verified')
      || (producerCurrent && producer.status === 'unverified')) return result('unverified');
  if (producerCurrent && producer.status === 'available') {
    // The producer's coverage proof is about its stored annual value. Do not
    // extend that proof to a partial normalized/raw series with a different sum.
    const a = amount(returned[0]);
    const b = amount(stored[0]);
    if (returned.length !== 1 || stored.length !== 1 || a === null || b === null
        || a < 0 || b < 0 || Math.abs(a - b) > 5e-9) return result('unverified');
    return result('available');
  }
  // A historical legacy value can still be shown as reported. Absence of a
  // producer coverage marker (including an old legacy assumed zero) is not an
  // affirmative proof of the newly completed year. No extra reads are needed.
  if (producerCurrent && producer.status === 'pending') return result('pending');
  return result(returned.length || stored.length ? 'unverified' : 'pending');
}

function isFreshDividendBasis(basis, current) {
  if (!basis || !Array.isArray(basis.records)) return false;
  const basisTime = Date.parse(String(basis.generated_at || ''));
  const currentTime = Date.parse(String(current?.updated_at || ''));
  return Number.isFinite(basisTime) && (!Number.isFinite(currentTime) || basisTime >= currentTime);
}

function hasVerifiedDividendBasis(basis) {
  return basis?.amount_verification_status === 'verified' && Array.isArray(basis.records)
    && !(basis.coverage?.documents_with_errors > 0)
    && basis.records.every(record => {
      const amount = finiteNumber(record?.amount);
      const raw = finiteNumber(record?.raw_amount);
      const factor = finiteNumber(record?.share_adjustment_factor);
      const historical = record?.source_amount_basis === 'historical_share_basis';
      const alreadyCurrent = ['current_share_basis', 'same_basis_no_subsequent_actions'].includes(record?.source_amount_basis);
      if (!isValidDividendEventDate(record?.date) || !(amount > 0) || !(raw > 0) || !(factor > 0)
          || (!historical && (!alreadyCurrent || factor !== 1))) return false;
      const expected = raw / factor;
      return Number.isFinite(expected) && Math.abs(amount - expected) <= Math.max(5e-9, Math.abs(expected) * 1e-12);
    });
}

export function isCurrentDividendBasis(basis, current) {
  return basis?.status === 'available' && isFreshDividendBasis(basis, current) && hasVerifiedDividendBasis(basis);
}

export function dividendBasisReviewStatus(basis, current) {
  if (basis?.status === 'review_required') return 'review_required';
  return isCurrentDividendBasis(basis, current) ? 'available' : 'review_required_amount_basis';
}

export function verifiedActionRatios(actionDocument, asOfDate) {
  if (actionDocument?.status !== 'available' || !Array.isArray(actionDocument.events)
      || (actionDocument.errors || []).length > 0
      || (actionDocument.coverage?.documents_with_errors || 0) > 0
      || (actionDocument.coverage?.conflicting_dates || []).length > 0) return null;
  const from = String(actionDocument.coverage?.disclosures_from || '');
  const to = String(actionDocument.coverage?.disclosures_to || '');
  if (!isValidDividendEventDate(from) || !isValidDividendEventDate(to) || to < asOfDate || from > to) return null;
  const ratios = new Map();
  for (const action of actionDocument.events || []) {
    const day = String(action?.effective_date || '');
    const ratio = finiteNumber(action?.ratio);
    if (!isValidDividendEventDate(day) || ratio === null || ratio <= 0) return null;
    if (ratios.has(day) && ratios.get(day) !== ratio) return null;
    ratios.set(day, ratio);
  }
  return { from, ratios };
}

export function currentShareBasisDps(record, issuerFinancialPeriods, actionDocument, asOfDate) {
  const sourceDps = finiteNumber(record?.annual_dps);
  const actions = verifiedActionRatios(actionDocument, asOfDate);
  if (sourceDps === null || !actions) return null;
  const periodKey = String(record?.period_end || record?.fiscal_period || record?.period || record?.fiscal_year || '').replaceAll('/', '-');
  const periods = (Array.isArray(issuerFinancialPeriods) ? issuerFinancialPeriods : []).filter(row => {
    const end = String(row?.period_end || '');
    return isValidDividendEventDate(end)
      && (end === periodKey || end.startsWith(periodKey + '-'));
  });
  if (periods.length !== 1) return null;
  const periodEnd = String(periods[0].period_end);
  if (actions.from > periodEnd || periodEnd > asOfDate) return null;
  // An annual amount may combine interim and final dividends around a split
  // occurring within that fiscal period. Without explicit basis evidence it
  // is not safe to divide the combined amount as if it were one event.
  const previousEnds = (issuerFinancialPeriods || []).map(row => String(row?.period_end || ''))
    .filter(day => isValidDividendEventDate(day) && day < periodEnd).sort();
  const periodStart = String(periods[0].period_start || '');
  const conservativeStart = [periodEnd.slice(0, 4) - 1, periodEnd.slice(5, 7), periodEnd.slice(8, 10)].join('-');
  const lowerBound = isValidDividendEventDate(periodStart) && periodStart < periodEnd
    ? periodStart : previousEnds.at(-1) || conservativeStart;
  if ([...actions.ratios].some(([day, ratio]) => day >= lowerBound && day <= periodEnd && ratio !== 1)) return null;
  let factor = 1;
  for (const [actionDate, ratio] of actions.ratios) {
    if (actionDate > periodEnd && actionDate <= asOfDate) factor *= ratio;
  }
  if (!Number.isFinite(factor) || factor <= 0) return null;
  return {
    value: sourceDps / factor,
    source_dps: sourceDps,
    share_adjustment_factor: factor,
    period_end: periodEnd,
    as_of: asOfDate,
  };
}
