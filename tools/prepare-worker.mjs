import { readFile, writeFile, mkdir, copyFile } from 'node:fs/promises';
import { resolve, join } from 'node:path';
import { pathToFileURL } from 'node:url';

/** Kotlin 2.3.21 emits a Node/browser loader and byte-compiled string helper modules. */
export function rewriteImportObject(source) {
  const nodeInit = /let require;\s*if \(typeof process !== 'undefined' && process\.release\.name === 'node'\) \{\s*const module = await import\(\/\* webpackIgnore: true \*\/'node:module'\);\s*const importMeta = import\.meta;\s*require = module\.default\.createRequire\(importMeta\.url\);\s*\}/g;
  const matches = [...source.matchAll(nodeInit)];
  if (matches.length !== 1) throw new Error('Unrecognized Kotlin import-object loader; expected one Node initialization block');
  let rewritten = source.replace(nodeInit, '');
  const nodeLoader = /\(\(typeof process !== 'undefined'\) && \(process\.release\.name === 'node'\)\) \? await import\(\/\* webpackIgnore: true \*\/'node:(buffer|os|path|fs)'\) : null/g;
  rewritten = rewritten.replace(nodeLoader, 'null');
  if (/\brequire\b|node:|await import\(/.test(rewritten)) {
    throw new Error('Unexpected Node or dynamic import dependency in Kotlin import object');
  }
  if (!rewritten.includes('export function setWasmExports(') || !rewritten.includes('export const importObject =')) {
    throw new Error('Kotlin import-object exports changed');
  }
  return rewritten;
}

export function rewriteBuiltins(source, moduleName) {
  const helpers = [];
  const rewritten = source.replace(
    /const (\w+) = new WebAssembly\.Module\(new Uint8Array\(\[([\s\S]*?)\]\)\);/g,
    (_, variable, values) => {
      const tokens = values.split(',').map(value => value.trim()).filter(Boolean);
      if (tokens.some(value => !/^0x[0-9a-f]{2}$/i.test(value))) throw new Error('Unexpected helper byte format');
      const bytes = Uint8Array.from(tokens.map(value => Number(value)));
      if (bytes[0] !== 0 || bytes[1] !== 97 || bytes[2] !== 115 || bytes[3] !== 109) throw new Error('Invalid Wasm helper');
      const filename = `${moduleName}.${variable}.wasm`;
      helpers.push({ filename, bytes });
      return `import ${variable} from './${filename}';`;
    },
  );
  if (helpers.length !== 2) throw new Error('Kotlin string builtins changed; expected two helper modules');
  if (/new WebAssembly\.Module|WebAssembly\.compile/.test(rewritten)) throw new Error('Runtime Wasm compilation remains in builtins');
  return { source: rewritten, helpers };
}

export async function prepareWorker(inputDirectory, outputDirectory, moduleName = 'hello') {
  if (!/^[a-zA-Z][a-zA-Z0-9_-]*$/.test(moduleName)) throw new Error('Invalid module name');
  const input = resolve(inputDirectory);
  const output = resolve(outputDirectory);
  if (input === output) throw new Error('Input and output must be different directories');
  const generatedMain = await readFile(join(input, `${moduleName}.mjs`), 'utf8');
  if (!generatedMain.includes('setWasmExports(exports);') || !generatedMain.includes('exports._start();') ||
      !/export const \{\s*fetch,/.test(generatedMain)) {
    throw new Error('Unrecognized Kotlin entry module or missing fetch export');
  }
  const imports = rewriteImportObject(await readFile(join(input, `${moduleName}.import-object.mjs`), 'utf8'));
  const builtins = rewriteBuiltins(await readFile(join(input, `${moduleName}.js-builtins.mjs`), 'utf8'), moduleName);
  await mkdir(output, { recursive: true });
  await copyFile(join(input, `${moduleName}.wasm`), join(output, `${moduleName}.wasm`));
  await writeFile(join(output, `${moduleName}.import-object.mjs`), imports);
  await writeFile(join(output, `${moduleName}.js-builtins.mjs`), builtins.source);
  for (const helper of builtins.helpers) await writeFile(join(output, helper.filename), helper.bytes);
  await writeFile(join(output, 'worker.mjs'), `import wasmModule from './${moduleName}.wasm';
import { importObject, setWasmExports } from './${moduleName}.import-object.mjs';

const instance = await WebAssembly.instantiate(wasmModule, importObject);
setWasmExports(instance.exports);
instance.exports._start();

export default {
  fetch(request, env, ctx) {
    return instance.exports.fetch(request, env, ctx);
  },
};
`);
  return { output, helperModules: builtins.helpers.length };
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const [, , input, output, moduleName] = process.argv;
  if (!input || !output) throw new Error('Usage: node tools/prepare-worker.mjs INPUT OUTPUT [MODULE_NAME]');
  const result = await prepareWorker(input, output, moduleName);
  console.log(`Prepared ${result.output} with ${result.helperModules} statically imported string helpers`);
}
