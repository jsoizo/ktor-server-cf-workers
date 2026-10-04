import assert from 'node:assert/strict';

const target = process.argv[2];
if (!target) throw new Error('Usage: node integration-test/cloudflare-smoke.mjs https://<worker>.workers.dev');
const base = new URL(target);
if (base.protocol !== 'https:') throw new Error('The smoke test requires an HTTPS Worker URL');
const request = (path, init = {}) => fetch(new URL(path, base), {
  ...init, signal: AbortSignal.timeout(30_000),
});

let response = await request('/');
assert.equal(response.status, 200);
assert.equal(await response.text(), 'Hello from Ktor/Wasm on Workers!');
assert.equal(await (await request('/hello/a%20b')).text(), 'Hello, a b!');
assert.equal(await (await request('/query?q=a%20b&q=c')).text(), 'a b|c');
const body = Uint8Array.from([0, 1, 127, 128, 255]);
response = await request('/echo', { method: 'POST', body });
assert.equal(response.status, 200);
assert.deepEqual(new Uint8Array(await response.arrayBuffer()), body);
response = await request('/', { method: 'HEAD' });
assert.equal(response.status, 200);
assert.equal(await response.text(), '');
assert.equal(response.headers.get('content-length'), String(Buffer.byteLength('Hello from Ktor/Wasm on Workers!')));
for (const status of [204, 205, 304]) {
  response = await request(`/empty/${status}`);
  assert.equal(response.status, status);
  assert.equal(await response.text(), '');
}
assert.equal((await request('/cookies')).headers.getSetCookie().length, 2);
assert.equal((await request('/missing')).status, 404);
assert.equal((await request('/error')).status, 500);
assert.equal(await (await request('/binding')).text(), 'GREETING configured: true');
response = await request('/echo', { method: 'POST', body: new Uint8Array(1024 * 1024 + 1) });
assert.equal(response.status, 413);
response = await request('/writer');
assert.equal(response.status, 200);
const bytes = new Uint8Array(await response.arrayBuffer());
assert.equal(bytes.length, 2 * 1024 * 1024);
assert.ok(bytes.every(byte => byte === 42));
const values = await Promise.all(Array.from({ length: 10 }, async (_, id) => {
  const response = await request(`/slow/${id}`);
  const text = await response.text();
  assert.equal(response.status, 200, text);
  return text;
}));
assert.deepEqual(values, Array.from({ length: 10 }, (_, id) => String(id)));
console.log(`Cloudflare smoke passed: ${base.origin}`);
