// Puts the whole app into one file, dist/farewise.html, that opens on any phone or computer.
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
const root = new URL('.', import.meta.url), read = f => readFileSync(new URL(f, root), 'utf8');
const html = read('index.html').replace(/<script src="([^"]+)"><\/script>/g, (_, f) => `<script>\n${read(f).replace(/<\/script/g, '<\\/script')}</script>\n`)
  .replace(/<link rel="stylesheet" href="([^"]+)">/g, (_, f) => `<style>\n${read(f)}</style>`);
mkdirSync(new URL('dist/', root), { recursive: true });
writeFileSync(new URL('dist/farewise.html', root), html);
