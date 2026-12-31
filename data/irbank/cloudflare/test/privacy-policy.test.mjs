import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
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

// Exact public HTML and header contract captured from production v93
// (01e763d5-87dd-49d2-a559-e3c66b27d5ca) and compared with 07e038a9a.
test('both public policy aliases preserve production body and headers for GET and HEAD', async () => {
  const expectedHeaders = {
    'cache-control': 'public, max-age=3600',
    'content-language': 'ja',
    'content-security-policy': "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    'content-type': 'text/html; charset=utf-8',
    'referrer-policy': 'no-referrer',
    'x-content-type-options': 'nosniff',
    'x-frame-options': 'DENY',
  };
  const expectedBody = '40bf33f2fa90f933bf2e453531bc295e9464bee4ec395bebc70c90802022d5fa';
  const noBindings = new Proxy({}, { get() { throw Error('Policy must not access any binding'); } });
  for (const path of ['/privacy', '/privacy-policy']) {
    for (const method of ['GET', 'HEAD']) {
      const response = await worker.fetch(new Request(`https://example.com${path}`, { method }), noBindings);
      assert.equal(response.status, 200);
      assert.equal(response.headers.get('location'), null);
      assert.deepEqual(Object.fromEntries(response.headers), expectedHeaders);
      const text = await response.text();
      if (method === 'HEAD') assert.equal(text, '');
      else assert.equal(createHash('sha256').update(text).digest('hex'), expectedBody);
    }
  }
});
