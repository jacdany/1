#!/usr/bin/env node
// Builds web/index.html — a single self-contained file — from the template + sources.
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const read = (p) => readFileSync(join(root, p), 'utf8');

const esc = (s) => s.replace(/<\/script/gi, '<\\/script');

const tpl = read('web/src/index.template.html');
const mqttJs = esc(read('node_modules/mqtt/dist/mqtt.min.js'));
const appJs = esc(read('web/src/app.js'));

const out = tpl
  .replace('/*__MQTT__*/', () => mqttJs)
  .replace('/*__APP__*/', () => appJs);

writeFileSync(join(root, 'web/index.html'), out);
console.log(`web/index.html written: ${(out.length / 1024).toFixed(1)} KB`);
