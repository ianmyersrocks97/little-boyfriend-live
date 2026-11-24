// node tools/web/stamp_version.mjs [webDir] [--with-dev]  -> (dev/ test stubs are left out of the precache unless --with-dev) writes VERSION (hash of every file under webDir) + PRECACHE list into webDir/sw.js. Run on the deploy copy.
import { readdirSync, readFileSync, writeFileSync, statSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { join, relative, resolve, dirname, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const WITH_DEV = process.argv.includes('--with-dev');
const dir = resolve(process.argv.slice(2).find(a => !a.startsWith('--')) || join(dirname(fileURLToPath(import.meta.url)), '../../web'));
const RE = /\/\*LBF_STAMP_START\*\/[\s\S]*?\/\*LBF_STAMP_END\*\//;
const walk = d => readdirSync(d).flatMap(n => { const p = join(d, n); return statSync(p).isDirectory() ? walk(p) : [p]; });
const files = walk(dir).map(p => relative(dir, p).replaceAll(sep, '/')).filter(f => WITH_DEV || !f.startsWith('dev/')).sort();
const swPath = join(dir, 'sw.js');
const sw = readFileSync(swPath, 'utf8');
const h = createHash('sha256');
for (const f of files) h.update(f + '\0').update(f === 'sw.js' ? sw.replace(RE, '') : readFileSync(join(dir, f))).update('\0');
const version = h.digest('hex').slice(0, 12);
const list = files.filter(f => f !== 'sw.js'); // index.html doubles as the '' start url (handled in sw.js)
const stamp = `/*LBF_STAMP_START*/\nconst VERSION = '${version}';\nconst PRECACHE = ${JSON.stringify(list, null, 1)};\n/*LBF_STAMP_END*/`;
writeFileSync(swPath, sw.replace(RE, () => stamp));
console.log(`stamped ${dir}: version ${version}, ${list.length} files`);
