// Builds the libraries the project Drawings viewer (src/main/resources/app/drawing-viewer.js) loads, into
// src/main/resources/vendor/, which the app serves at /app/vendor/{file}. Run `npm install && npm run build` here after
// changing a version in package.json, and commit what it writes. Nothing else writes into that folder.
//
//   three.js  three.js and its orbit controls (2D and 3D views of IFC models and DXF drawings)
//   dxf.js    dxf-viewer: a DXF drawing in two dimensions, with its text, hatches, blocks and layers
//   ifc.js    web-ifc, beside web-ifc.wasm: the geometry of an IFC model
//   pdf.mjs, pdf.worker.mjs   pdf.js, prebuilt: a PDF drawing's pages
//   noto-sans-*.woff          the font dxf-viewer draws a drawing's text with
//   THIRD-PARTY-NOTICES.txt   the licence of every package bundled here
import { build } from 'esbuild';
import { copyFileSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync, existsSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const out = resolve(here, '../../src/main/resources/vendor');
const modules = join(here, 'node_modules');

rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });

const result = await build({
  entryPoints: { three: 'src/three.js', dxf: 'src/dxf.js', ifc: 'src/ifc.js' },
  absWorkingDir: here,
  bundle: true,
  splitting: true,
  format: 'esm',
  platform: 'browser',
  target: 'es2020',
  minify: true,
  legalComments: 'none',
  chunkNames: 'chunk-[hash]',
  outdir: out,
  metafile: true,
  logLevel: 'warning',
});

const copies = [
  ['pdfjs-dist/build/pdf.min.mjs', 'pdf.mjs'],
  ['pdfjs-dist/build/pdf.worker.min.mjs', 'pdf.worker.mjs'],
  ['web-ifc/web-ifc.wasm', 'web-ifc.wasm'],
  ['@fontsource/noto-sans/files/noto-sans-latin-400-normal.woff', 'noto-sans-latin.woff'],
  ['@fontsource/noto-sans/files/noto-sans-latin-ext-400-normal.woff', 'noto-sans-latin-ext.woff'],
];
for (const [from, to] of copies) copyFileSync(join(modules, from), join(out, to));

// Every package whose code ended up in a bundle or a copy, with its licence text.
const packageOf = path => {
  const parts = path.split('node_modules/')[1]?.split('/');
  if (!parts) return null;
  return parts[0].startsWith('@') ? `${parts[0]}/${parts[1]}` : parts[0];
};
const names = new Set(Object.keys(result.metafile.inputs).map(packageOf).filter(Boolean));
copies.forEach(([from]) => names.add(packageOf(`node_modules/${from}`)));
const licenceFile = dir => readdirSync(dir).find(f => /^(licen[cs]e|copying)(\.(md|txt))?$/i.test(f));
const notices = [...names].sort().map(name => {
  const dir = join(modules, name);
  const meta = JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8'));
  const repo = typeof meta.repository === 'string' ? meta.repository : meta.repository?.url || meta.homepage || '';
  const file = licenceFile(dir);
  const text = file ? readFileSync(join(dir, file), 'utf8').trim() : `Licence: ${meta.license}`;
  return `${name} ${meta.version} (${meta.license})\nSource: ${repo}\n\n${text}\n`;
});
writeFileSync(join(out, 'THIRD-PARTY-NOTICES.txt'),
  'Third-party software in this folder, built by scripts/drawing-vendor. Each package is unmodified; its source is at the address given.\n\n'
  + notices.join(`\n${'='.repeat(78)}\n\n`));

for (const file of readdirSync(out).sort()) {
  const size = readFileSync(join(out, file)).length;
  console.log(`${file.padEnd(32)} ${(size / 1024).toFixed(0).padStart(6)} KB`);
}
if (!existsSync(join(out, 'three.js'))) throw new Error('three.js was not built');
