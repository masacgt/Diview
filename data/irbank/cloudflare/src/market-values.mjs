export function finiteNumber(value) {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

export function yfinanceV2Code(value) {
  const code = String(value || '').trim().toUpperCase().replace(/\.T$/, '');
  if (/^[A-Z0-9]{4}$/.test(code)) return code;
  // J-Quants pads ordinary four-character TSE codes with a trailing zero;
  // listed class shares use their distinct five-character code as the Yahoo symbol.
  if (/^[A-Z0-9]{5}$/.test(code)) return code.endsWith('0') ? code.slice(0, 4) : code;
  return null;
}

export function yfinanceV2Symbol(code) {
  const normalized = yfinanceV2Code(code);
  return normalized ? `${normalized}.T` : null;
}

export function isValidDividendEventDate(value) {
  const date = String(value || '');
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) return false;
  const timestamp = Date.parse(date + 'T00:00:00.000Z');
  return Number.isFinite(timestamp) && new Date(timestamp).toISOString().slice(0, 10) === date;
}
