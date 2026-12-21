import crypto from 'node:crypto';
import { createApp } from './app.js';

const port = Number.parseInt(process.env.PORT || '8000', 10);
const dataDir = process.env.DATA_DIR || '/data/apks';
const publicBaseUrl = process.env.PUBLIC_BASE_URL || 'https://apks.martinrevert.com.ar/apks';
const adminUser = process.env.ADMIN_USER || 'martin';
const adminPassword = process.env.ADMIN_PASSWORD || '';
const sessionSecret = process.env.SESSION_SECRET || crypto.randomBytes(32).toString('hex');

if (!adminPassword) {
  console.error('[splash-admin] FATAL: ADMIN_PASSWORD environment variable is required.');
  process.exit(1);
}

const server = createApp({
  dataDir,
  publicBaseUrl,
  adminUser,
  adminPassword,
  sessionSecret
});

server.listen(port, '0.0.0.0', () => {
  console.log(`[splash-admin] Listening on http://0.0.0.0:${port}`);
  console.log(`[splash-admin] DATA_DIR=${dataDir}`);
  console.log(`[splash-admin] PUBLIC_BASE_URL=${publicBaseUrl}`);
});
