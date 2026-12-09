import test from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';

test('public privacy policy is accessible without API bindings and does not load third-party scripts', async () => {
  const response = await worker.fetch(new Request('https://example.com/privacy'), {});
  assert.equal(response.status, 200);
  assert.match(response.headers.get('content-type'), /^text\/html; charset=utf-8$/);
  assert.equal(response.headers.get('content-language'), 'ja');
  assert.equal(response.headers.get('x-frame-options'), 'DENY');
  assert.match(response.headers.get('content-security-policy'), /default-src 'none'/);
  const html = await response.text();
  assert.match(html, /Google Driveバックアップ/);
  assert.match(html, /お問い合わせ/);
  assert.doesNotMatch(html, /<script\b|https?:\/\/[^"']+\.js/i);
});

test('public privacy policy supports HEAD without returning a body', async () => {
  const response = await worker.fetch(new Request('https://example.com/privacy', { method: 'HEAD' }), {});
  assert.equal(response.status, 200);
  assert.equal(await response.text(), '');
});
