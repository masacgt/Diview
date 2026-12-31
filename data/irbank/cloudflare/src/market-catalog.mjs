import { json } from './http-json.mjs';
import { YFINANCE_V2_ROOT, readV2Json } from './market-documents.mjs';
import { finiteNumber, yfinanceV2Code } from './market-values.mjs';

export const CATALOG_GENERATION_PATTERN = /^\d{4}-\d{2}-\d{2}(?:-[0-9a-f]{32})?$/;

export const COMMITTED_CATALOG = Symbol('committedCatalog');

export class UncommittedCatalogError extends Error {}

function validCatalogDay(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const time = Date.parse(`${value}T00:00:00.000Z`);
  return Number.isFinite(time) && new Date(time).toISOString().slice(0, 10) === value;
}

function validCatalogGeneration(value) {
  return typeof value === 'string' && CATALOG_GENERATION_PATTERN.test(value)
    && validCatalogDay(value.slice(0, 10));
}

export async function readV2Manifest(env) {
  // A null object alone means legacy absence. Parse failure or a present
  // malformed pointer must not fall back to catalog/current.json.
  const object = await env.MARKET_DATA?.get(`${YFINANCE_V2_ROOT}/manifest.json`);
  return object ? { value: await object.json() } : null;
}

export function manifestActiveGeneration(manifest) {
  const generation = manifest?.value?.active_generation;
  return validCatalogGeneration(generation) ? generation : null;
}

export async function readCatalogGeneration(env, generation) {
  const document = await readV2Json(env, `${YFINANCE_V2_ROOT}/catalog/generations/${generation}.json`);
  return document?.generation === generation && document.market_data_date === generation.slice(0, 10)
    && Array.isArray(document.items) ? document : null;
}

export function identityReviewCodes(manifestOrCatalog, includePending = true) {
  const doc = manifestOrCatalog?.value ?? manifestOrCatalog;
  const primary = doc?.identity_review_codes ?? [];
  const pending = includePending ? (doc?.identity_pending_codes ?? []) : [];
  if (!Array.isArray(primary) || !Array.isArray(pending)) throw new Error('invalid identity review manifest field');
  const rows = [...primary, ...pending];
  if (!Array.isArray(rows) || rows.some(code => typeof code !== 'string' || yfinanceV2Code(code) !== code)) {
    throw new Error('invalid identity review manifest field');
  }
  return new Set(rows);
}

export async function currentIdentityReviewCodes(env) {
  const manifest = await readV2Manifest(env);
  if (manifest && !manifestActiveGeneration(manifest)) throw new Error('invalid identity manifest');
  if (!manifest) {
    // A genuinely legacy catalog predates the pointer. A modern mirror must
    // not become authoritative merely because its manifest is missing.
    const mirror = await readV2Json(env, `${YFINANCE_V2_ROOT}/catalog/current.json`);
    if (mirror?.listing_metadata_version === 1) throw new Error('modern identity manifest missing');
  }
  return identityReviewCodes(manifest);
}

export function identityReviewResponse(code, fields = {}) {
  return json({ error: 'issuer_identity_review_required', code, identity_status: 'review_required', ...fields }, 409);
}

export function listingMasterMap(catalog) {
  if (catalog?.listing_metadata_version !== 1 || !Array.isArray(catalog.listing_master)) return null;
  return new Map(catalog.listing_master.map(row => [row.code, row]));
}

export function listingMetadata(row, quoteDate = null) {
  return {
    listing_status: ['active', 'inactive'].includes(row?.listing_status) ? row.listing_status : 'unknown',
    listing_checked_at: row?.listing_checked_at || null,
    listing_source: row?.listing_source || null,
    edinet_code: row?.edinet_code || null,
    isin: row?.isin || null,
    identity_status: row?.identity_status || 'unverified',
    quote_status: quoteDate ? 'available' : 'unavailable',
    quote_date: quoteDate,
  };
}

export function committedQuote(row, marketDataDate) {
  const close = finiteNumber(row?.price);
  if (!(close > 0) || row.quote_date !== marketDataDate || !validCatalogDay(marketDataDate)) return null;
  // Legacy immutable generations have no previous close; don't borrow a
  // change from a mutable symbol document, even on the same trading day.
  const previous = finiteNumber(row.previous_close);
  const currency = typeof row.currency === 'string' && /^[A-Z]{3}$/.test(row.currency) ? row.currency : null;
  const quote = { close, date: marketDataDate, currency };
  if (previous > 0 && currency === 'JPY') {
    const change = close - previous;
    quote.previous_close = previous;
    quote.change = Number(change.toFixed(8));
    quote.change_percent = Number((100 * change / previous).toFixed(8));
  }
  return quote;
}

export async function readV2Catalog(env, requestedGeneration = '', knownManifest = undefined) {
  let manifest;
  try {
    manifest = knownManifest === undefined ? await readV2Manifest(env) : knownManifest;
  } catch {
    return null;
  }
  let catalog;
  if (manifest) {
    const active = manifestActiveGeneration(manifest);
    if (!active) return null;
    const allowed = Array.isArray(manifest.value.previous_active_generations)
      ? manifest.value.previous_active_generations.slice(0, 8).filter(validCatalogGeneration) : [];
    if (requestedGeneration && requestedGeneration !== active && !allowed.includes(requestedGeneration)) {
      throw new UncommittedCatalogError();
    }
    try {
      catalog = await readCatalogGeneration(env, requestedGeneration || active);
    } catch {
      return null;
    }
  } else {
    const key = requestedGeneration
      ? `${YFINANCE_V2_ROOT}/catalog/generations/${requestedGeneration}.json`
      : `${YFINANCE_V2_ROOT}/catalog/current.json`;
    catalog = await readV2Json(env, key);
  }
  if (!catalog || !Array.isArray(catalog.items)) return catalog;
  if (!manifest && catalog.listing_metadata_version === 1) return null;
  const blocked = identityReviewCodes(manifest);
  for (const code of identityReviewCodes(catalog)) blocked.add(code);
  return {
    ...catalog,
    identity_review_codes: [...new Set([...identityReviewCodes(manifest, false), ...identityReviewCodes(catalog, false)])],
    identity_pending_codes: manifest?.value?.identity_pending_codes ?? catalog.identity_pending_codes ?? [],
    identity_review_revision: manifest?.value?.identity_review_revision || null,
    [COMMITTED_CATALOG]: Boolean(manifest),
    items: catalog.items.filter(row => !blocked.has(row.code)).map(raw => {
      // A historical committed catalog can predate the collector's omission of
      // obsolete quote values, so normalize those on read as well.
      const row = manifest && !committedQuote(raw, catalog.market_data_date)
        ? { ...raw, price: null, quote_date: null, previous_close: undefined, yield_rate: null, yield_source: null }
        : raw;
      if (row?.dividend_period !== 'trailing_12_months') return row;
      return row.dividend_status === 'no_dividend'
        ? {
            ...row,
            annual_dividend_per_share: 0,
            dividend_period: 'yfinance_reported_no_dividend',
            yield_rate: 0,
            yield_basis: 'yfinance_reported_no_dividend',
          }
        : {
          ...row,
          annual_dividend_per_share: null,
          dividend_period: 'unknown',
          yield_rate: null,
          yield_basis: null,
        };
    }),
  };
}
