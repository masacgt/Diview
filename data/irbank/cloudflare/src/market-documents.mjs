import { sharedMarketJson, sharedMarketDocuments } from './market-read-cache.mjs';
import { finiteNumber, isValidDividendEventDate, yfinanceV2Code, yfinanceV2Symbol } from './market-values.mjs';

export const YFINANCE_V2_ROOT = 'market/yfinance/v2';

const IRBANK_SHARE_SPLITS_ROOT = 'market/irbank/v1/events/share-splits';

export async function readV2Json(env, key) {
  return sharedMarketJson(env, key, async () => {
    const object = await env.MARKET_DATA?.get(key);
    if (!object) return null;
    const document = await object.json();
    // Sync retains the last known close internally for recovery. A failed
    // price field is never a current quote, even if the old close is positive.
    if (key.startsWith(`${YFINANCE_V2_ROOT}/securities/`) && key.endsWith('/current.json')
        && document?.field_status?.price === 'failed') {
      return { ...document, price: null };
    }
    return document;
  });
}

export async function listV2Documents(env, prefix) {
  return sharedMarketDocuments(env, prefix, () => loadV2Documents(env, prefix));
}

async function loadV2Documents(env, prefix) {
  const documents = [];
  let cursor;
  do {
    const page = await env.MARKET_DATA.list({ prefix, limit: 1000, cursor });
    for (const item of page.objects || []) {
      const document = await readV2Json(env, item.key);
      if (document) documents.push(document);
    }
    cursor = page.truncated ? page.cursor : undefined;
  } while (cursor);
  return documents;
}

export async function readV2DividendHistoryBounds(env, symbol) {
  try {
    const [currentDocuments, archivedDocuments] = await Promise.all([
      listV2Documents(env, `${YFINANCE_V2_ROOT}/securities/${symbol}/dividends/`),
      listV2Documents(env, `${YFINANCE_V2_ROOT}/archive/events/${symbol}/dividends/`),
    ]);
    const dates = [...currentDocuments, ...archivedDocuments]
      .flatMap(document => Array.isArray(document.records) ? document.records : [])
      .map(record => String(record?.date || '').slice(0, 10))
      .filter(value => /^\d{4}-\d{2}-\d{2}$/.test(value))
      .sort();
    return {
      status: dates.length ? 'available' : 'empty',
      start: dates[0] || null,
      end: dates.length ? dates[dates.length - 1] : null,
    };
  } catch {
    return { status: 'failed', start: null, end: null };
  }
}

export async function readIssuerShareActions(env, code) {
  const normalized = yfinanceV2Code(code);
  return normalized
    ? readV2Json(env, `${IRBANK_SHARE_SPLITS_ROOT}/${normalized}.json`)
    : null;
}

export async function readNormalizedDividendBasis(env, symbol) {
  const normalized = yfinanceV2Symbol(symbol);
  return normalized
    ? readV2Json(env, `${YFINANCE_V2_ROOT}/securities/${normalized}/dividend_basis/current.json`)
    : null;
}

export async function readV2DividendEvents(env, code, years) {
  const symbol = yfinanceV2Symbol(code);
  if (!symbol || !env.MARKET_DATA) return null;
  const documents = await Promise.all(years.map(async year => {
    const key = `${YFINANCE_V2_ROOT}/securities/${symbol}/dividends/${year}.json`;
    return readV2Json(env, key);
  }));
  if (documents.every(document => !document)) return null;
  const validDocuments = documents.map((document, index) => ({
    year: years[index], document,
  })).filter(({ year, document }) => Array.isArray(document?.records)
    && document.records.every(event => isValidDividendEventDate(event?.date)
      && Number(String(event.date).slice(0, 4)) === year && finiteNumber(event.amount) > 0));
  return {
    records: documents.flatMap(document => Array.isArray(document?.records) ? document.records : []),
    verifiedYears: validDocuments.map(({ year }) => year),
    invalidYears: years.filter((year, index) => documents[index] && !validDocuments.some(value => value.year === year)),
  };
}

export async function readV2SplitEvents(env, code, years) {
  const symbol = yfinanceV2Symbol(code);
  if (!symbol || !env.MARKET_DATA) return null;
  const documents = await Promise.all(years.map(async year => {
    const key = `${YFINANCE_V2_ROOT}/securities/${symbol}/splits/${year}.json`;
    return readV2Json(env, key);
  }));
  if (documents.every(document => !document)) return null;
  return documents.flatMap(document => Array.isArray(document?.records) ? document.records : []);
}

export async function readV2MonthlyPrices(env, code, months) {
  const symbol = yfinanceV2Symbol(code);
  if (!symbol || !env.MARKET_DATA) return null;
  const years = [...new Set(months.map(month => month.slice(0, 4)))];
  const documents = await Promise.all(years.flatMap(year => [
    readV2Json(env, `${YFINANCE_V2_ROOT}/archive/prices/monthly/${symbol}/${year}.json`),
    readV2Json(env, `${YFINANCE_V2_ROOT}/securities/${symbol}/prices/monthly/${year}.json`),
  ]));
  if (documents.every(document => !document)) return null;
  const points = new Map();
  for (const point of documents.flatMap(document => Array.isArray(document?.points) ? document.points : [])) {
    if (!point || typeof point !== 'object') continue;
    const month = String(point.month || '');
    const previous = points.get(month);
    if ((previous?.verification_status === 'unverified'
        || (!month.endsWith('-12') && previous?.verification_status === 'verified'))
        && point.verification_status !== 'verified' && point.verification_status !== 'unverified') continue;
    points.set(month, point);
  }
  return months.map(month => points.get(month))
    .filter(point => point && (point.verification_status === 'unverified'
      || (finiteNumber(point.close) > 0 && (String(point.month).endsWith('-12')
        || (point.verification_status === 'verified' && isValidDividendEventDate(point.date)
          && String(point.date).slice(0, 7) === point.month)))))
    .map(point => point.verification_status === 'unverified'
      ? { month: point.month, date: point.date, close: null, verification_status: 'unverified' }
      : { month: point.month, date: point.date, close: point.close,
          ...(point.verification_status === 'verified' ? { verification_status: 'verified' } : {}) });
}
