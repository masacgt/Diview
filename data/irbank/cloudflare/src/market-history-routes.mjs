import { json } from './http-json.mjs';
import { currentIdentityReviewCodes, identityReviewCodes, identityReviewResponse, readV2Catalog } from './market-catalog.mjs';
import {
  YFINANCE_V2_ROOT, readV2Json, readNormalizedDividendBasis, readIssuerShareActions,
  readV2DividendEvents, readV2SplitEvents, readV2MonthlyPrices,
} from './market-documents.mjs';
import { dividendBasisReviewStatus, isCurrentDividendBasis } from './market-history-policy.mjs';
import { finiteNumber, isValidDividendEventDate, yfinanceV2Code, yfinanceV2Symbol } from './market-values.mjs';

export async function dividendMonthsResponse(url, env) {
  if (!env.MARKET_DATA) return json({ error: 'market_data_unavailable' }, 503);
  const rawSymbols = String(url.searchParams.get('symbols') || '').split(',').map(value => value.trim());
  const symbols = [...new Set(rawSymbols.map(value => value.toUpperCase()))];
  const rawEventYear = url.searchParams.get('event_year');
  const requestedEventYear = rawEventYear == null ? null : Number(rawEventYear);
  const rawEventYears = url.searchParams.get('event_years');
  const requestedEventYears = rawEventYears == null ? null : rawEventYears.split(',').map(value => Number(value.trim()));
  if (symbols.length === 0 || symbols.length > 50 || symbols.some(symbol => !/^[A-Z0-9.^_=-]{1,32}$/.test(symbol))) {
    return json({ error: 'invalid_request' }, 400);
  }

  const todayParts = Object.fromEntries(new Intl.DateTimeFormat('en', {
    timeZone: 'Asia/Tokyo', year: 'numeric', month: '2-digit', day: '2-digit'
  }).formatToParts(new Date()).map(part => [part.type, part.value]));
  const asOf = `${todayParts.year}-${todayParts.month}-${todayParts.day}`;
  const requestedYears = requestedEventYear != null ? [requestedEventYear] : requestedEventYears;
  const hasInvalidRequestedYears = requestedYears != null && (
    requestedYears.length === 0 || requestedYears.length > 10
    || new Set(requestedYears).size !== requestedYears.length
    || requestedYears.some(year => !Number.isInteger(year) || year < 1900 || year > Number(asOf.slice(0, 4)))
  );
  if ((rawEventYear != null && rawEventYears != null) || hasInvalidRequestedYears) {
    return json({ error: 'invalid_request' }, 400);
  }
  const cutoff = new Date(Date.parse(`${asOf}T00:00:00.000Z`) - 365 * 24 * 60 * 60 * 1000)
    .toISOString().slice(0, 10);
  try {
    const blocked = await currentIdentityReviewCodes(env);
    const rightsDatesObject = await env.MARKET_DATA.get(`${YFINANCE_V2_ROOT}/derived/rights_dates/current.json`);
    const rightsDatesDocument = rightsDatesObject ? await rightsDatesObject.json() : null;
    const rightsRecords = Array.isArray(rightsDatesDocument?.records) ? rightsDatesDocument.records : [];
    const rightsDatesByEvent = new Map(rightsRecords
      .map(event => [`${String(event.symbol || '').toUpperCase()}|${String(event.ex_dividend_date || '')}`, {
        finalRightsDate: event.final_rights_date || null,
        recordDate: event.record_date || null,
        paymentStartDate: event.payment_start_date || null,
      }]));
    const estimatedEventsBySymbol = new Map();
    for (const event of rightsRecords) {
      if (event.event_type !== 'history_estimated') continue;
      const symbol = String(event.symbol || '').toUpperCase();
      const eventDate = String(event.ex_dividend_date || '');
      if (!symbol || !/^\d{4}-\d{2}-\d{2}$/.test(eventDate) || eventDate <= asOf) continue;
      const current = estimatedEventsBySymbol.get(symbol);
      if (!current || eventDate < String(current.ex_dividend_date || '')) {
        estimatedEventsBySymbol.set(symbol, event);
      }
    }
    const items = await Promise.all(symbols.map(async symbol => {
      if (blocked.has(yfinanceV2Code(symbol))) return {
        symbol, history_status: 'review_required_issuer_identity', months: [], events: [], upcoming_event: null };
      const years = requestedYears != null
        ? requestedYears
        : [Number(asOf.slice(0, 4)), Number(asOf.slice(0, 4)) - 1];
      const v2Symbol = yfinanceV2Symbol(symbol);
      const [v2Events, current, dividendBasis] = await Promise.all([
        readV2DividendEvents(env, symbol, years),
        v2Symbol ? readV2Json(env, `${YFINANCE_V2_ROOT}/securities/${v2Symbol}/current.json`) : Promise.resolve(null),
        readNormalizedDividendBasis(env, symbol),
      ]);
      const basisPresent = dividendBasis != null;
      const basisCurrent = isCurrentDividendBasis(dividendBasis, current);
      const sourceEvents = basisPresent
        ? basisCurrent ? dividendBasis.records.filter(event => years.includes(Number(String(event?.date || '').slice(0, 4)))) : []
        : v2Events?.records;
      const storedHistoryStatus = current?.field_status?.dividend_history
        || (sourceEvents ? (sourceEvents.length > 0 ? 'available' : 'empty') : 'not_fetched');
      const estimatedHistoryEvent = estimatedEventsBySymbol.get(symbol);
      const historyStatus = basisPresent && !basisCurrent
        ? dividendBasisReviewStatus(dividendBasis, current)
        : estimatedHistoryEvent && ['empty', 'not_fetched'].includes(storedHistoryStatus)
          ? 'available' : storedHistoryStatus;
      // Partition existence or explicit successful dated observation is evidence.
      // A symbol-wide 'available'/'empty' status alone does not cover omitted years.
      const actionHistory = current?.action_history;
      const coverageStart = String(actionHistory?.coverage_start || '');
      const coverageEnd = String(actionHistory?.coverage_end || '');
      const verifiedEventYears = ['available', 'empty'].includes(storedHistoryStatus)
        && ['available', 'empty'].includes(historyStatus)
        ? years.filter(year => !(v2Events?.invalidYears || []).includes(year)
          && (!basisPresent || (sourceEvents.filter(event => Number(String(event?.date || '').slice(0, 4)) === year)
            .every(event => isValidDividendEventDate(event?.date) && finiteNumber(event.amount) > 0)
            && (v2Events?.records || []).filter(event => Number(String(event?.date || '').slice(0, 4)) === year)
            .every(raw => sourceEvents.some(event => event.date === raw.date))))
          && ((v2Events?.verifiedYears || []).includes(year)
          || (actionHistory?.status === 'success'
            && isValidDividendEventDate(coverageStart)
            && isValidDividendEventDate(coverageEnd)
            && coverageStart <= (requestedYears == null ? [cutoff, `${year}-01-01`].sort().at(-1) : `${year}-01-01`)
            && coverageEnd >= [asOf, `${year}-12-31`].sort()[0]
            && !v2Events?.records.some(event => Number(String(event?.date || '').slice(0, 4)) === year))))
        : [];
      const calendarExDate = String(current?.calendar?.ex_dividend_date || '');
      const rawUpcoming = finiteNumber(current?.statistics?.exDividendDate);
      const statisticsExDate = rawUpcoming ? new Date(rawUpcoming * 1000).toISOString().slice(0, 10) : null;
      const calendarUpcoming = /^\d{4}-\d{2}-\d{2}$/.test(calendarExDate) && calendarExDate > asOf
        ? calendarExDate : null;
      const estimatedHistoryDate = estimatedHistoryEvent?.ex_dividend_date > asOf
        ? estimatedHistoryEvent.ex_dividend_date : null;
      const statisticsUpcoming = /^\d{4}-\d{2}-\d{2}$/.test(String(statisticsExDate || '')) && statisticsExDate > asOf
        ? statisticsExDate : null;
      const upcomingExDate = estimatedHistoryDate || calendarUpcoming || statisticsUpcoming;
      const upcomingRightsDates = upcomingExDate && upcomingExDate > asOf
        ? rightsDatesByEvent.get(`${symbol}|${upcomingExDate}`) || null
        : null;
      const calendarPaymentStartDate = String(
        calendarExDate === upcomingExDate ? current?.calendar?.payment_start_date || '' : '');
      const usesHistoryEstimate = Boolean(estimatedHistoryDate && upcomingExDate === estimatedHistoryDate);
      const usesCalendarDate = Boolean(!usesHistoryEstimate && calendarUpcoming && upcomingExDate === calendarUpcoming);
      const upcomingEvent = upcomingExDate && upcomingExDate > asOf ? {
        ex_dividend_date: upcomingExDate,
        final_rights_date: upcomingRightsDates?.finalRightsDate || null,
        record_date: upcomingRightsDates?.recordDate || null,
        ...(/^\d{4}-\d{2}-\d{2}$/.test(calendarPaymentStartDate)
          ? { payment_start_date: calendarPaymentStartDate }
          : {}),
        estimated_from_history: usesHistoryEstimate,
        ex_dividend_date_status: usesHistoryEstimate
          ? 'estimated_from_dividend_history'
          : usesCalendarDate
          ? current?.field_status?.upcoming_ex_dividend_date || 'available'
          : current?.field_status?.statistics_exDividendDate || 'legacy_statistics',
        source: usesHistoryEstimate
          ? estimatedHistoryEvent?.source || 'Yahoo Finance historical dividend event dates'
          : usesCalendarDate
          ? current?.calendar?.source || 'Yahoo Finance via yfinance Ticker.calendar'
          : 'Yahoo Finance via yfinance Ticker.get_info',
      } : null;
      if (sourceEvents) {
        const selectedByDate = new Map();
        let conflictingDates = false;
        for (const event of sourceEvents) {
          const eventDate = String(event?.date || '');
          const amount = finiteNumber(event?.amount);
          if (!isValidDividendEventDate(eventDate) || amount === null || amount <= 0) continue;
          const previous = selectedByDate.get(eventDate);
          if (previous && previous.amount !== amount) conflictingDates = true;
          else selectedByDate.set(eventDate, event);
        }
        const events = [...selectedByDate.values()].filter(event => {
          const date = String(event?.date || '');
          const amount = finiteNumber(event?.amount);
          return isValidDividendEventDate(date) &&
            (requestedYears != null
              ? requestedYears.includes(Number(date.slice(0, 4))) && date <= asOf
              : date >= cutoff && date <= asOf) && amount > 0;
        }).map(event => {
          const eventDate = String(event.date);
          const rightsDates = rightsDatesByEvent.get(symbol + '|' + eventDate) || {};
          const paymentStartDate = String(event.payment_start_date || rightsDates.paymentStartDate || '');
          return { date: eventDate, amount: finiteNumber(event.amount),
            amount_basis: basisCurrent ? dividendBasis.amount_basis
              : current?.dividend?.event_amount_basis || 'yfinance_split_adjusted_assumption',
            ...(basisCurrent ? {
              source: 'Yahoo raw dividends normalized with issuer-filed share actions',
              raw_amount: finiteNumber(event.raw_amount),
              share_adjustment_factor: finiteNumber(event.share_adjustment_factor),
            } : {}),
            row_repaired_by_yfinance: event.row_repaired_by_yfinance === true,
            final_rights_date: rightsDates.finalRightsDate || null, record_date: rightsDates.recordDate || null,
            ...(/^\d{4}-\d{2}-\d{2}$/.test(paymentStartDate)
              ? { payment_start_date: paymentStartDate }
              : {}) };
        }).sort((a, b) => a.date.localeCompare(b.date));
        const resolvedEvents = conflictingDates ? [] : events;
        return {
          symbol,
          history_status: conflictingDates ? 'review_required_conflicting_same_date_values' : historyStatus,
          verified_event_years: conflictingDates ? [] : verifiedEventYears,
          ...(rawEventYears == null ? {} : { requested_event_years: requestedYears }),
          amount_basis: basisCurrent ? dividendBasis.amount_basis
            : current?.dividend?.event_amount_basis || 'yfinance_split_adjusted_assumption',
          months: [...new Set(resolvedEvents
            .filter(event => rawEventYears == null || event.date >= cutoff)
            .map(event => Number(event.date.slice(5, 7))))].sort((a, b) => a - b),
          events: resolvedEvents,
          upcoming_event: upcomingEvent,
        };
      }
      return {
        symbol,
        history_status: historyStatus,
        verified_event_years: verifiedEventYears,
        ...(rawEventYears == null ? {} : { requested_event_years: requestedYears }),
        months: [], events: [], upcoming_event: upcomingEvent,
      };
    }));
    return json({ as_of: asOf, lookback_days: 365,
      rights_dates_generated_at: rightsDatesDocument?.generated_at || null, items });
  } catch {
    return json({ error: 'dividend_history_unavailable' }, 503);
  }
}

export async function shareSplitHistoryResponse(url, env) {
  if (!env.MARKET_DATA) return json({ error: 'market_data_unavailable' }, 503);
  const code = yfinanceV2Code(url.searchParams.get('code'));
  const from = String(url.searchParams.get('from') || '');
  const to = String(url.searchParams.get('to') || '');
  const isValidDate = value => {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
    const timestamp = Date.parse(`${value}T00:00:00.000Z`);
    return Number.isFinite(timestamp) && new Date(timestamp).toISOString().slice(0, 10) === value;
  };
  if (!code || !isValidDate(from) || !isValidDate(to)
    || from > to || Number(to.slice(0, 4)) - Number(from.slice(0, 4)) > 9) {
    return json({ error: 'invalid_request' }, 400);
  }
  const symbol = yfinanceV2Symbol(code);
  const years = Array.from(
    { length: Number(to.slice(0, 4)) - Number(from.slice(0, 4)) + 1 },
    (_, index) => Number(from.slice(0, 4)) + index,
  );
  try {
    const blocked = await currentIdentityReviewCodes(env);
    if (blocked.has(code)) return identityReviewResponse(code);
    const [events, current, issuerActions] = await Promise.all([
      readV2SplitEvents(env, code, years),
      symbol ? readV2Json(env, `${YFINANCE_V2_ROOT}/securities/${symbol}/current.json`) : Promise.resolve(null),
      readIssuerShareActions(env, code),
    ]);
    const records = (events || []).map(event => {
      const date = String(event?.date || '');
      const ratio = finiteNumber(event?.ratio);
      return /^\d{4}-\d{2}-\d{2}$/.test(date) && date >= from && date <= to
        && ratio != null && ratio > 0 && Math.abs(ratio - 1) > 1e-9
        ? { date, ratio, _source: 'Yahoo Finance' }
        : null;
    }).filter(Boolean);
    for (const action of issuerActions?.events || []) {
      const date = String(action?.effective_date || '');
      const ratio = finiteNumber(action?.ratio);
      if (/^\d{4}-\d{2}-\d{2}$/.test(date) && date >= from && date <= to
        && ratio != null && ratio > 0 && Math.abs(ratio - 1) > 1e-9) {
        records.push({ date, ratio, _source: 'IRBANK issuer disclosure', action_type: action.action_type,
          source_documents: action.sources || [] });
      }
    }
    const issuerEvents = records.filter(event => event._source === 'IRBANK issuer disclosure');
    const yahooEvents = records.filter(event => event._source !== 'IRBANK issuer disclosure');
    const matchedYahooEvents = new Set();
    for (const issuerEvent of issuerEvents) {
      for (const yahooEvent of yahooEvents) {
        const dayDistance = Math.abs(Date.parse(`${issuerEvent.date}T00:00:00Z`)
          - Date.parse(`${yahooEvent.date}T00:00:00Z`)) / 86400000;
        if (dayDistance <= 5 && Math.abs(issuerEvent.ratio - yahooEvent.ratio)
          <= Math.max(1e-12, Math.abs(issuerEvent.ratio) * 1e-8)) {
          matchedYahooEvents.add(yahooEvent);
        }
      }
    }
    const mergedByDate = new Map();
    let actionConflicts = false;
    for (const event of [...issuerEvents, ...yahooEvents.filter(row => !matchedYahooEvents.has(row))]
      .sort((a, b) => a.date.localeCompare(b.date))) {
      const existing = mergedByDate.get(event.date);
      if (existing && Math.abs(existing.ratio - event.ratio) > Math.max(1e-12, Math.abs(existing.ratio) * 1e-8)) {
        actionConflicts = true;
        continue;
      }
      if (!existing || event._source === 'IRBANK issuer disclosure') mergedByDate.set(event.date, event);
    }
    const uniqueRecords = (actionConflicts ? [] : [...mergedByDate.values()])
      .sort((a, b) => a.date.localeCompare(b.date))
      .map(({ _source, ...event }) => _source === 'IRBANK issuer disclosure'
        ? { ...event, source: _source, source_documents: event.source_documents }
        : { date: event.date, ratio: event.ratio });
    const storedHistoryStatus = current?.field_status?.split_history;
    const historyStatus = actionConflicts ? 'review_required_conflicting_ratios'
      : issuerActions?.status === 'review_required' || (issuerActions?.errors || []).length
        ? 'review_required_incomplete_issuer_coverage'
      : uniqueRecords.length > 0
      ? 'available'
      : storedHistoryStatus || (events ? 'empty' : 'not_fetched');
    return json({ code, history_status: historyStatus, events: uniqueRecords });
  } catch {
    return json({ error: 'share_split_history_unavailable' }, 503);
  }
}

export async function monthlyPriceHistoryResponse(url, env) {
  if (!env.MARKET_DATA) return json({ error: 'market_data_unavailable' }, 503);
  const codes = [...new Set(String(url.searchParams.get('codes') || '')
    .split(',')
    .map(value => yfinanceV2Code(value))
    .filter(Boolean))];
  const months = [...new Set(String(url.searchParams.get('months') || '')
    .split(',')
    .map(value => value.trim())
    .filter(value => /^\d{4}-(0[1-9]|1[0-2])$/.test(value)))];
  if (codes.length === 0 || codes.length > 20 || months.length === 0 || months.length > 12) {
    return json({ error: 'invalid_request' }, 400);
  }

  const todayParts = Object.fromEntries(new Intl.DateTimeFormat('en', {
    timeZone: 'Asia/Tokyo', year: 'numeric', month: '2-digit', day: '2-digit'
  }).formatToParts(new Date()).map(part => [part.type, part.value]));
  const today = `${todayParts.year}-${todayParts.month}-${todayParts.day}`;
  const catalog = await readV2Catalog(env);
  const stableMarketDate = String(catalog?.market_data_date || '');
  if (!/^\d{4}-\d{2}-\d{2}$/.test(stableMarketDate)) {
    return json({ error: 'market_data_unavailable' }, 503);
  }
  const currentMonth = today.slice(0, 7);
  const cutoffs = months.map(month => {
    if (month >= currentMonth) return [month, stableMarketDate];
    const nextMonth = new Date(`${month}-01T00:00:00.000Z`);
    nextMonth.setUTCMonth(nextMonth.getUTCMonth() + 1);
    nextMonth.setUTCDate(0);
    return [month, nextMonth.toISOString().slice(0, 10)];
  });
  const blocked = identityReviewCodes(catalog);
  const items = (await Promise.all(codes.map(async code => {
    if (blocked.has(code)) return { code, prices: [], identity_status: 'review_required' };
    const v2Prices = await readV2MonthlyPrices(env, code, months);
    // A collection run may have written a month-end partition before the
    // stable catalog changes. Do not expose a future close until publication.
    return { code, prices: (v2Prices || []).filter(point => point.date <= stableMarketDate) };
  }))).filter(Boolean);
  return json({ items, requested_months: months });
}
