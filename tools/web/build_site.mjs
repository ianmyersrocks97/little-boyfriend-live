// node tools/web/build_site.mjs  -> dist/site/little-boyfriend/app/ = web/ minus dev/ and non-runtime docs, with sw.js stamped (version + precache).
// This folder is what later goes into the site repo (mominc.online/little-boyfriend/app/). Nothing here touches the site repo.
import { cpSync, rmSync, mkdirSync, readdirSync, statSync } from 'node:fs';
import { resolve, dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const out = join(root, 'dist/site/little-boyfriend/app');
rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });
const skip = p => /[\\/]dev([\\/]|$)/.test(p) || /(PROVENANCE|README)\.md$/.test(p) || /effects\.schema\.json$/.test(p);
cpSync(join(root, 'web'), out, { recursive: true, filter: p => !skip(p) });
console.log(execFileSync(process.execPath, [join(root, 'tools/web/stamp_version.mjs'), out], { encoding: 'utf8' }).trim());
const size = d => readdirSync(d).reduce((n, f) => { const p = join(d, f); return n + (statSync(p).isDirectory() ? size(p) : statSync(p).size); }, 0);
console.log(`built ${out}: ${(size(out) / 1048576).toFixed(2)} MB`);
