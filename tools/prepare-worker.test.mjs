import { test } from 'node:test';
import assert from 'node:assert/strict';
import { rewriteImportObject, rewriteBuiltins } from './prepare-worker.mjs';

const nodeInit = `let require;
if (typeof process !== 'undefined' && process.release.name === 'node') {
    const module = await import(/* webpackIgnore: true */'node:module');
    const importMeta = import.meta;
    require = module.default.createRequire(importMeta.url);
}`;
const knownExports = 'export function setWasmExports(exports) {}\nexport const importObject = {};';

test('removes Node startup and lazy Node-only library imports', () => {
  const source = nodeInit + `\nconst loadFs = ((module) => () => module)(((typeof process !== 'undefined') && (process.release.name === 'node')) ? await import(/* webpackIgnore: true */'node:fs') : null);\n` + knownExports;
  const result = rewriteImportObject(source);
  assert.doesNotMatch(result, /node:|\brequire\b|await import/);
  assert.match(result, /const loadFs = \(\(module\) => \(\) => module\)\(null\)/);
});

test('rejects changed compiler loaders and new dynamic dependencies', () => {
  assert.throws(() => rewriteImportObject(knownExports), /Unrecognized/);
  assert.throws(() => rewriteImportObject(nodeInit + knownExports + "\nconst value = await import('node:net');"), /Unexpected/);
});

test('extracts embedded Wasm helpers into statically imported modules', () => {
  const bytes = '0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00';
  const source = `const first = new WebAssembly.Module(new Uint8Array([${bytes}]));\nconst second = new WebAssembly.Module(new Uint8Array([${bytes}]));`;
  const result = rewriteBuiltins(source, 'hello');
  assert.equal(result.helpers.length, 2);
  for (const helper of result.helpers) assert.ok(WebAssembly.validate(helper.bytes));
  assert.match(result.source, /import first from '.\/hello.first.wasm'/);
  assert.doesNotMatch(result.source, /new WebAssembly.Module/);
});

test('fails when compiler helper format changes', () => {
  assert.throws(() => rewriteBuiltins('', 'hello'), /expected two/);
  assert.throws(() => rewriteBuiltins('const x = new WebAssembly.Module(new Uint8Array([value]));', 'hello'), /byte format/);
});
