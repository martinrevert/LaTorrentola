import crypto from 'node:crypto';

export const SESSION_COOKIE_NAME = 'splash_admin_session';
export const SESSION_MAX_AGE_SECONDS = 12 * 60 * 60;

function sha256Digest(value) {
  return crypto.createHash('sha256').update(String(value ?? ''), 'utf8').digest();
}

export function verifyCredentials(inputUser, inputPassword, expectedUser, expectedPassword) {
  if (!expectedUser || !expectedPassword) return false;
  const userMatch = crypto.timingSafeEqual(sha256Digest(inputUser), sha256Digest(expectedUser));
  const passMatch = crypto.timingSafeEqual(sha256Digest(inputPassword), sha256Digest(expectedPassword));
  return userMatch && passMatch;
}

function signPayload(payloadB64, secret) {
  return crypto.createHmac('sha256', secret).update(payloadB64, 'utf8').digest('base64url');
}

export function createSessionToken(username, secret, nowMs = Date.now()) {
  const expMs = nowMs + SESSION_MAX_AGE_SECONDS * 1000;
  const payload = Buffer.from(JSON.stringify({ u: username, exp: expMs }), 'utf8').toString('base64url');
  const sig = signPayload(payload, secret);
  return `${payload}.${sig}`;
}

export function verifySessionToken(token, secret, nowMs = Date.now()) {
  if (typeof token !== 'string' || !token.includes('.') || !secret) return null;
  const parts = token.split('.');
  if (parts.length !== 2) return null;
  const [payloadB64, sig] = parts;
  if (!payloadB64 || !sig) return null;

  const expectedSig = signPayload(payloadB64, secret);
  const sigBuf = Buffer.from(sig, 'utf8');
  const expectedBuf = Buffer.from(expectedSig, 'utf8');
  if (sigBuf.length !== expectedBuf.length || !crypto.timingSafeEqual(sigBuf, expectedBuf)) {
    return null;
  }

  try {
    const decoded = JSON.parse(Buffer.from(payloadB64, 'base64url').toString('utf8'));
    if (!decoded || typeof decoded.u !== 'string' || typeof decoded.exp !== 'number') return null;
    if (decoded.exp <= nowMs) return null;
    return { username: decoded.u, exp: decoded.exp };
  } catch {
    return null;
  }
}

export function parseCookies(cookieHeader) {
  const cookies = Object.create(null);
  if (typeof cookieHeader !== 'string' || cookieHeader.length === 0) return cookies;
  for (const rawPair of cookieHeader.split(';')) {
    const idx = rawPair.indexOf('=');
    if (idx <= 0) continue;
    const key = rawPair.slice(0, idx).trim();
    const val = rawPair.slice(idx + 1).trim();
    try {
      cookies[key] = decodeURIComponent(val);
    } catch {
      cookies[key] = val;
    }
  }
  return cookies;
}

export function buildSessionCookie(token) {
  return `${SESSION_COOKIE_NAME}=${encodeURIComponent(token)}; HttpOnly; SameSite=Strict; Path=/; Max-Age=${SESSION_MAX_AGE_SECONDS}`;
}

export function buildClearSessionCookie() {
  return `${SESSION_COOKIE_NAME}=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0`;
}
