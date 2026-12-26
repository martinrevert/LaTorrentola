import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  SESSION_COOKIE_NAME,
  buildClearSessionCookie,
  buildSessionCookie,
  createSessionToken,
  parseCookies,
  verifyCredentials,
  verifySessionToken
} from './auth.js';
import { HttpError, MAX_UPLOAD_BYTES, createSplashStore } from './splashStore.js';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const DEFAULT_PUBLIC_DIR = path.resolve(__dirname, '..', 'public');

const STATIC_MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.json': 'application/json; charset=utf-8'
};

function sendJson(res, statusCode, data, extraHeaders = {}) {
  const body = JSON.stringify(data);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'Content-Length': Buffer.byteLength(body),
    ...extraHeaders
  });
  res.end(body);
}

function readJsonBody(req, maxBytes = 256 * 1024) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', (chunk) => {
      total += chunk.length;
      if (total > maxBytes) {
        req.destroy();
        reject(new HttpError(413, 'Payload JSON demasiado grande.'));
        return;
      }
      chunks.push(chunk);
    });
    req.on('error', () => reject(new HttpError(400, 'Error leyendo la solicitud.')));
    req.on('end', () => {
      if (total === 0) {
        resolve({});
        return;
      }
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      } catch {
        reject(new HttpError(400, 'JSON malformado.'));
      }
    });
  });
}

function serveStaticFile(res, publicDir, relativeName) {
  const target = path.resolve(publicDir, relativeName);
  if (!target.startsWith(path.resolve(publicDir) + path.sep) || !fs.existsSync(target)) {
    sendJson(res, 404, { error: 'Not found' });
    return;
  }
  const ext = path.extname(target).toLowerCase();
  const contentType = STATIC_MIME_TYPES[ext] || 'application/octet-stream';
  const stat = fs.statSync(target);
  res.writeHead(200, {
    'Content-Type': contentType,
    'Content-Length': stat.size,
    'Cache-Control': 'no-cache',
    'X-Content-Type-Options': 'nosniff'
  });
  fs.createReadStream(target).pipe(res);
}

function serveVideoWithRange(req, res, filePath) {
  if (!fs.existsSync(filePath)) {
    sendJson(res, 404, { error: 'Archivo de video no encontrado.' });
    return;
  }
  const stat = fs.statSync(filePath);
  const total = stat.size;
  const rangeHeader = req.headers.range;

  if (rangeHeader) {
    const match = /^bytes=(\d*)-(\d*)$/.exec(rangeHeader.trim());
    if (!match || (match[1] === '' && match[2] === '')) {
      res.writeHead(416, { 'Content-Range': `bytes */${total}` });
      res.end();
      return;
    }
    let start;
    let end;
    if (match[1] === '') {
      const suffixLength = Number.parseInt(match[2], 10);
      if (!Number.isFinite(suffixLength) || suffixLength <= 0 || total === 0) {
        res.writeHead(416, { 'Content-Range': `bytes */${total}` });
        res.end();
        return;
      }
      start = Math.max(0, total - suffixLength);
      end = total - 1;
    } else {
      start = Number.parseInt(match[1], 10);
      end = match[2] ? Number.parseInt(match[2], 10) : total - 1;
    }
    if (!Number.isFinite(start) || !Number.isFinite(end) || start > end || start >= total) {
      res.writeHead(416, { 'Content-Range': `bytes */${total}` });
      res.end();
      return;
    }
    const clampedEnd = Math.min(end, total - 1);
    res.writeHead(206, {
      'Content-Type': 'video/mp4',
      'Accept-Ranges': 'bytes',
      'Content-Range': `bytes ${start}-${clampedEnd}/${total}`,
      'Content-Length': clampedEnd - start + 1,
      'Cache-Control': 'no-store'
    });
    fs.createReadStream(filePath, { start, end: clampedEnd }).pipe(res);
    return;
  }

  res.writeHead(200, {
    'Content-Type': 'video/mp4',
    'Accept-Ranges': 'bytes',
    'Content-Length': total,
    'Cache-Control': 'no-store'
  });
  fs.createReadStream(filePath).pipe(res);
}

function decodePathParam(raw) {
  try {
    return decodeURIComponent(raw);
  } catch {
    throw new HttpError(400, 'Parámetro de ruta inválido.');
  }
}

export function createApp({
  dataDir,
  publicBaseUrl,
  adminUser,
  adminPassword,
  sessionSecret,
  publicDir = DEFAULT_PUBLIC_DIR,
  probeVideo
}) {
  const store = createSplashStore({ dataDir, publicBaseUrl, probeVideo });
  store.ensureSplashDir();

  function getAuthenticatedSession(req) {
    const cookies = parseCookies(req.headers.cookie);
    const token = cookies[SESSION_COOKIE_NAME];
    return verifySessionToken(token, sessionSecret);
  }

  function requireAuth(req) {
    const session = getAuthenticatedSession(req);
    if (!session) {
      throw new HttpError(401, 'Sesión requerida.');
    }
    return session;
  }

  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url || '/', 'http://localhost');
      const method = (req.method || 'GET').toUpperCase();
      const pathname = url.pathname;

      if (method === 'GET' && pathname === '/health') {
        sendJson(res, 200, { ok: true, service: 'latorrentola-splash-admin' });
        return;
      }

      if (method === 'GET' && pathname === '/') {
        serveStaticFile(res, publicDir, 'index.html');
        return;
      }
      if (method === 'GET' && (pathname === '/styles.css' || pathname === '/app.js')) {
        serveStaticFile(res, publicDir, pathname.slice(1));
        return;
      }

      if (method === 'GET' && pathname === '/api/auth/me') {
        const session = getAuthenticatedSession(req);
        if (!session) {
          sendJson(res, 401, { authenticated: false });
          return;
        }
        sendJson(res, 200, { authenticated: true, username: session.username });
        return;
      }

      if (method === 'POST' && pathname === '/api/auth/login') {
        const body = await readJsonBody(req);
        if (!verifyCredentials(body.username, body.password, adminUser, adminPassword)) {
          sendJson(res, 401, { error: 'Usuario o contraseña incorrectos.' });
          return;
        }
        const token = createSessionToken(adminUser, sessionSecret);
        sendJson(
          res,
          200,
          { authenticated: true, username: adminUser },
          { 'Set-Cookie': buildSessionCookie(token) }
        );
        return;
      }

      if (method === 'POST' && pathname === '/api/auth/logout') {
        sendJson(res, 200, { authenticated: false }, { 'Set-Cookie': buildClearSessionCookie() });
        return;
      }

      if (method === 'GET' && pathname === '/api/splash/state') {
        requireAuth(req);
        store.cleanupStaleStaging();
        const state = await store.getState();
        sendJson(res, 200, state);
        return;
      }

      // Campaign Manager CRUD API
      if (method === 'GET' && pathname === '/api/splash/campaigns') {
        requireAuth(req);
        store.cleanupStaleStaging();
        const state = await store.getState();
        sendJson(res, 200, {
          serverTimeMs: state.serverTimeMs,
          status: state.status,
          activeCampaignId: state.activeCampaignId,
          nextCampaignId: state.nextCampaignId,
          campaigns: state.campaigns
        });
        return;
      }

      if (method === 'POST' && pathname === '/api/splash/campaigns') {
        requireAuth(req);
        const body = await readJsonBody(req);
        const updatedState = await store.createCampaign(body);
        sendJson(res, 201, updatedState);
        return;
      }

      const reactivateMatch = /^\/api\/splash\/campaigns\/([^/]+)\/reactivate$/.exec(pathname);
      if (method === 'POST' && reactivateMatch) {
        requireAuth(req);
        const id = decodePathParam(reactivateMatch[1]);
        const body = await readJsonBody(req);
        const updatedState = await store.reactivateCampaign(id, body);
        sendJson(res, 200, updatedState);
        return;
      }

      const toggleMatch = /^\/api\/splash\/campaigns\/([^/]+)\/toggle$/.exec(pathname);
      if (method === 'POST' && toggleMatch) {
        requireAuth(req);
        const id = decodePathParam(toggleMatch[1]);
        const body = await readJsonBody(req);
        const updatedState = await store.toggleCampaign(id, body.enabled, {
          forceOverride: Boolean(body.forceOverride)
        });
        sendJson(res, 200, updatedState);
        return;
      }

      const campaignItemMatch = /^\/api\/splash\/campaigns\/([^/]+)$/.exec(pathname);
      if (campaignItemMatch) {
        requireAuth(req);
        const id = decodePathParam(campaignItemMatch[1]);
        if (method === 'PUT') {
          const body = await readJsonBody(req);
          const updatedState = await store.updateCampaign(id, body);
          sendJson(res, 200, updatedState);
          return;
        }
        if (method === 'DELETE') {
          const updatedState = await store.deleteCampaign(id);
          sendJson(res, 200, updatedState);
          return;
        }
      }

      const uploadMatch = /^\/api\/splash\/upload\/(mobile|tv)$/.exec(pathname);
      if (method === 'POST' && uploadMatch) {
        requireAuth(req);
        const declaredLength = Number(req.headers['content-length']);
        if (Number.isFinite(declaredLength) && declaredLength > MAX_UPLOAD_BYTES) {
          req.resume();
          sendJson(
            res,
            413,
            { error: `El archivo supera el límite máximo de ${MAX_UPLOAD_BYTES / (1024 * 1024)} MB.` },
            { Connection: 'close' }
          );
          return;
        }
        const variant = uploadMatch[1];
        try {
          const staged = await store.stageUploadStream(variant, req);
          sendJson(res, 200, staged);
        } catch (uploadErr) {
          if (uploadErr instanceof HttpError) {
            sendJson(res, uploadErr.statusCode, { error: uploadErr.message }, { Connection: 'close' });
            return;
          }
          throw uploadErr;
        }
        return;
      }

      // Backward-compatible legacy publish / disable endpoints
      if (method === 'POST' && pathname === '/api/splash/publish') {
        requireAuth(req);
        const body = await readJsonBody(req);
        const updatedState = await store.publishManifest(body);
        sendJson(res, 200, updatedState);
        return;
      }

      if (method === 'POST' && pathname === '/api/splash/disable') {
        requireAuth(req);
        const updatedState = await store.disableSplash();
        sendJson(res, 200, updatedState);
        return;
      }

      const mediaMatch = /^\/api\/splash\/media\/([^/]+)$/.exec(pathname);
      if (method === 'GET' && mediaMatch) {
        requireAuth(req);
        const decodedName = decodePathParam(mediaMatch[1]);
        const safePath = store.resolveSafeSplashFile(decodedName, { allowStaging: true });
        serveVideoWithRange(req, res, safePath);
        return;
      }

      sendJson(res, 404, { error: 'Ruta no encontrada.' });
    } catch (err) {
      if (err instanceof HttpError) {
        const payload = err.details
          ? { error: err.message, ...err.details }
          : { error: err.message };
        sendJson(res, err.statusCode, payload);
        return;
      }
      sendJson(res, 500, { error: 'Error interno del servidor.' });
    }
  });

  server.store = store;
  return server;
}
