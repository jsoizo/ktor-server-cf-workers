import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { resolve, join } from 'node:path';
import { readdir, readFile } from 'node:fs/promises';
import deploymentConfig from '../samples/hello/cloudflare.config.ts';
import { Miniflare, Log, LogLevel } from 'miniflare';

let worker;
before(async () => {
  const modulesRoot = resolve('samples/hello/build/worker');
  const modules = {};
  for (const filename of await readdir(modulesRoot)) {
    modules[filename] = {
      type: filename.endsWith('.wasm') ? 'wasm' : 'esm',
      contents: await readFile(join(modulesRoot, filename)),
    };
  }
  const { entrypoint, ...config } = deploymentConfig.worker;
  worker = new Miniflare({
    workers: [{
      config: { ...config, manifest: { mainModule: 'worker.mjs', modulesRoot, modules } },
    }],
    log: new Log(LogLevel.ERROR),
  });
  await worker.ready;
});
after(async () => { await worker?.dispose(); });
const fetchWorker = (path, init) => worker.dispatchFetch(`https://example.com${path}`, init);

test('Wasm application responds through the workerd fetch handler', async () => {
  const response = await fetchWorker('/');
  assert.equal(response.status, 200);
  assert.equal(await response.text(), 'Hello from Ktor/Wasm on Workers!');
});

test('Ktor decodes route parameters and repeated query values', async () => {
  assert.equal(await (await fetchWorker('/hello/a%20b')).text(), 'Hello, a b!');
  assert.equal(await (await fetchWorker('/query?q=a%20b&q=c')).text(), 'a b|c');
});

test('binary POST survives Request, Wasm, Ktor and Response', async () => {
  const body = Uint8Array.from([0, 1, 127, 128, 255]);
  const response = await fetchWorker('/echo', { method: 'POST', body });
  assert.equal(response.status, 200);
  assert.deepEqual(new Uint8Array(await response.arrayBuffer()), body);
});

test('incoming body exceeding the configured limit returns 413', async () => {
  const response = await fetchWorker('/echo', { method: 'POST', body: new Uint8Array(1024 * 1024 + 1) });
  assert.equal(response.status, 413);
});

test('HEAD has no body and keeps the GET content length', async () => {
  const response = await fetchWorker('/', { method: 'HEAD' });
  assert.equal(response.status, 200);
  assert.equal(await response.text(), '');
  assert.equal(response.headers.get('Content-Length'), String(Buffer.byteLength('Hello from Ktor/Wasm on Workers!')));
});

test('bodyless HTTP statuses produce valid Runtime API responses', async () => {
  for (const status of [204, 205, 304]) {
    const response = await fetchWorker(`/empty/${status}`);
    assert.equal(response.status, status);
    assert.equal(await response.text(), '');
  }
});

test('Set-Cookie fields are kept separate', async () => {
  const response = await fetchWorker('/cookies');
  assert.equal(response.status, 200);
  assert.equal(response.headers.getSetCookie().length, 2);
});

test('unmatched routes and application exceptions retain HTTP status', async () => {
  assert.equal((await fetchWorker('/missing')).status, 404);
  assert.equal((await fetchWorker('/error')).status, 500);
});

test('bindings are available in the current call', async () => {
  const response = await fetchWorker('/binding');
  assert.equal(response.status, 200);
  assert.equal(await response.text(), 'GREETING configured: true');
});

test('large channel writer completes without a socket or deadlock', async () => {
  const response = await fetchWorker('/writer');
  assert.equal(response.status, 200);
  const bytes = new Uint8Array(await response.arrayBuffer());
  assert.equal(bytes.length, 2 * 1024 * 1024);
  assert.ok(bytes.every(byte => byte === 42));
});

test('overlapping fetch calls retain their route values', async () => {
  const values = await Promise.all(Array.from({ length: 10 }, async (_, id) => {
    const response = await fetchWorker(`/slow/${id}`);
    const body = await response.text();
    assert.equal(response.status, 200, body);
    return body;
  }));
  assert.deepEqual(values, Array.from({ length: 10 }, (_, id) => String(id)));
});
