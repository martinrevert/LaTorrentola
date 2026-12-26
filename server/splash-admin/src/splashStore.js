import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const execFileAsync = promisify(execFile);

export const MAX_UPLOAD_BYTES = 15 * 1024 * 1024;
export const MAX_PROMPT_LENGTH = 8000;
export const DEFAULT_BG_HEX = '#6CE00E';
export const SLUG_REGEX = /^[A-Za-z0-9_-]{1,64}$/;
export const HEX_COLOR_REGEX = /^#([A-Fa-f0-9]{6}|[A-Fa-f0-9]{8})$/;
export const SAFE_MP4_NAME_REGEX = /^[A-Za-z0-9._-]+\.mp4$/;
export const STAGING_FILE_REGEX = /^\.staging_(mobile|tv)_\d+_[a-f0-9]{8}\.mp4$/;

export class HttpError extends Error {
  constructor(statusCode, message, details = null) {
    super(message);
    this.name = 'HttpError';
    this.statusCode = statusCode;
    this.details = details;
  }
}

export function hasMp4MagicBytes(buffer) {
  if (!Buffer.isBuffer(buffer) || buffer.length < 12) return false;
  return buffer.subarray(4, 8).toString('ascii') === 'ftyp';
}

export function sanitizeHexColor(raw) {
  const trimmed = typeof raw === 'string' ? raw.trim() : '';
  return HEX_COLOR_REGEX.test(trimmed) ? trimmed.toUpperCase() : null;
}

export function sanitizePromptText(raw) {
  if (raw === undefined || raw === null) return null;
  if (typeof raw !== 'string') {
    throw new HttpError(400, 'El prompt debe ser un texto.');
  }
  const trimmed = raw.trim();
  if (!trimmed) return null;
  if (trimmed.length > MAX_PROMPT_LENGTH) {
    throw new HttpError(400, `El prompt supera el límite máximo de ${MAX_PROMPT_LENGTH} caracteres.`);
  }
  return trimmed;
}

export function extractFilenameFromUrl(url) {
  if (typeof url !== 'string' || !url.trim()) return null;
  try {
    const parsed = new URL(url.trim());
    const base = path.posix.basename(parsed.pathname);
    return SAFE_MP4_NAME_REGEX.test(base) ? base : null;
  } catch {
    const base = path.posix.basename(url.trim());
    return SAFE_MP4_NAME_REGEX.test(base) ? base : null;
  }
}

export function computeFileSha256(filePath) {
  return new Promise((resolve, reject) => {
    const hash = crypto.createHash('sha256');
    const stream = fs.createReadStream(filePath);
    stream.on('data', (chunk) => hash.update(chunk));
    stream.on('error', reject);
    stream.on('end', () => resolve(hash.digest('hex')));
  });
}

export function rangesOverlap(startA, endA, startB, endB) {
  return startA <= endB && startB <= endA;
}

export function findAllOverlappingCampaigns(campaigns, { excludeId = null, startAtEpochMs, endAtEpochMs }) {
  const conflicts = [];
  for (const existing of campaigns) {
    if (!existing || !existing.enabled) continue;
    if (excludeId && existing.id === excludeId) continue;
    const otherStart = Number(existing.startAtEpochMs);
    const otherEnd = Number(existing.endAtEpochMs);
    if (!Number.isFinite(otherStart) || !Number.isFinite(otherEnd) || otherEnd <= otherStart) continue;
    if (rangesOverlap(startAtEpochMs, endAtEpochMs, otherStart, otherEnd)) {
      conflicts.push(existing);
    }
  }
  return conflicts.sort((a, b) => a.startAtEpochMs - b.startAtEpochMs);
}

export function findOverlappingCampaign(campaigns, opts) {
  return findAllOverlappingCampaigns(campaigns, opts)[0] || null;
}

function parseFrameRate(rawRate) {
  if (typeof rawRate !== 'string' || !rawRate.includes('/')) return null;
  const [num, den] = rawRate.split('/').map(Number);
  if (!Number.isFinite(num) || !Number.isFinite(den) || den === 0) return null;
  return Math.round((num / den) * 100) / 100;
}

function formatUtcRange(startMs, endMs) {
  const s = new Date(startMs).toISOString().slice(0, 16).replace('T', ' ');
  const e = new Date(endMs).toISOString().slice(0, 16).replace('T', ' ');
  return `${s} → ${e} UTC`;
}

export async function probeVideoWithFfprobe(filePath) {
  try {
    const { stdout } = await execFileAsync(
      'ffprobe',
      [
        '-v',
        'quiet',
        '-print_format',
        'json',
        '-show_format',
        '-show_streams',
        filePath
      ],
      { timeout: 5000, maxBuffer: 1024 * 1024 }
    );
    const data = JSON.parse(stdout);
    const streams = Array.isArray(data.streams) ? data.streams : [];
    const videoStream = streams.find((s) => s.codec_type === 'video') || null;
    const audioStream = streams.find((s) => s.codec_type === 'audio') || null;
    const durationSec = data.format?.duration ? Math.round(Number(data.format.duration) * 100) / 100 : null;
    const sizeBytes = data.format?.size ? Number(data.format.size) : null;
    const width = videoStream?.width ?? null;
    const height = videoStream?.height ?? null;
    const videoCodec = videoStream?.codec_name ?? null;
    const pixFmt = videoStream?.pix_fmt ?? null;
    const audioCodec = audioStream?.codec_name ?? null;
    const fps = parseFrameRate(videoStream?.avg_frame_rate || videoStream?.r_frame_rate);

    const warnings = [];
    if (!videoStream) {
      warnings.push('No se detectó pista de video.');
    } else {
      if (videoCodec && videoCodec !== 'h264') {
        warnings.push(`Codec de video "${videoCodec}" (recomendado: h264).`);
      }
      if (pixFmt && pixFmt !== 'yuv420p') {
        warnings.push(`Formato de píxel "${pixFmt}" (recomendado: yuv420p).`);
      }
    }
    if (durationSec !== null && durationSec > 11) {
      warnings.push(`Duración de ${durationSec}s (máximo recomendado: 10s; timeout app: 12s).`);
    }
    if (sizeBytes !== null && sizeBytes > 5 * 1024 * 1024) {
      warnings.push(`Tamaño ${(sizeBytes / (1024 * 1024)).toFixed(2)} MB (recomendado: < 5 MB).`);
    }

    return {
      width,
      height,
      durationSec,
      videoCodec,
      pixFmt,
      audioCodec,
      fps,
      warnings
    };
  } catch {
    return null;
  }
}

export function createSplashStore({
  dataDir,
  publicBaseUrl,
  probeVideo = probeVideoWithFfprobe
}) {
  const normalizedDataDir = path.resolve(dataDir);
  const splashDir = path.join(normalizedDataDir, 'splash');
  const manifestPath = path.join(normalizedDataDir, 'splash_manifest.json');
  const campaignsPath = path.join(normalizedDataDir, 'splash_campaigns.json');
  const apkManifestPath = path.join(normalizedDataDir, 'manifest.json');
  const baseUrl = String(publicBaseUrl || '').trim().replace(/\/+$/, '');
  let writeQueue = Promise.resolve();

  /** Serializes store mutations so concurrent requests never operate on stale campaign lists. */
  function withWriteLock(fn) {
    const run = writeQueue.then(fn, fn);
    writeQueue = run.then(() => undefined, () => undefined);
    return run;
  }

  function ensureSplashDir() {
    fs.mkdirSync(splashDir, { recursive: true, mode: 0o755 });
    return splashDir;
  }

  function resolveSafeSplashFile(filename, { allowStaging = false } = {}) {
    if (typeof filename !== 'string' || filename.length === 0) {
      throw new HttpError(400, 'Nombre de archivo inválido.');
    }
    if (path.basename(filename) !== filename) {
      throw new HttpError(400, 'Nombre de archivo no permitido.');
    }
    const isStaging = STAGING_FILE_REGEX.test(filename);
    const isRegular = SAFE_MP4_NAME_REGEX.test(filename);
    if (!isRegular && !(allowStaging && isStaging)) {
      throw new HttpError(400, 'Solo se permiten archivos .mp4 seguros.');
    }
    const resolvedSplashDir = path.resolve(splashDir);
    const resolvedTarget = path.resolve(resolvedSplashDir, filename);
    if (!resolvedTarget.startsWith(resolvedSplashDir + path.sep)) {
      throw new HttpError(400, 'Ruta de archivo fuera de /splash.');
    }
    return resolvedTarget;
  }

  function readApkHealth() {
    try {
      if (!fs.existsSync(apkManifestPath)) {
        return { exists: false };
      }
      const parsed = JSON.parse(fs.readFileSync(apkManifestPath, 'utf8'));
      return {
        exists: true,
        versionCode: parsed.versionCode ?? null,
        versionName: parsed.versionName ?? null,
        apkFileName: parsed.apkFileName ?? null,
        publishedAt: parsed.publishedAt ?? null
      };
    } catch {
      return { exists: false, error: true };
    }
  }

  function readSplashManifest() {
    try {
      if (!fs.existsSync(manifestPath)) return null;
      return JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
    } catch {
      return null;
    }
  }

  function writeJsonAtomic(targetPath, obj) {
    fs.mkdirSync(normalizedDataDir, { recursive: true, mode: 0o755 });
    const serialized = `${JSON.stringify(obj, null, 2)}\n`;
    const tmpPath = `${targetPath}.${process.pid}.${crypto.randomBytes(4).toString('hex')}.tmp`;
    try {
      fs.writeFileSync(tmpPath, serialized, { encoding: 'utf8', mode: 0o644 });
      fs.chmodSync(tmpPath, 0o644);
      fs.renameSync(tmpPath, targetPath);
    } catch (err) {
      try {
        if (fs.existsSync(tmpPath)) fs.unlinkSync(tmpPath);
      } catch {
        // ignore
      }
      throw err;
    }
  }

  function normalizePersistedCampaign(raw, fallbackNowMs = Date.now()) {
    if (!raw || typeof raw !== 'object') return null;
    const id = typeof raw.id === 'string' ? raw.id.trim() : '';
    if (!SLUG_REGEX.test(id)) return null;
    const version = Number.isInteger(raw.version) && raw.version >= 1 ? raw.version : 1;
    const startAtEpochMs = Number(raw.startAtEpochMs);
    const endAtEpochMs = Number(raw.endAtEpochMs);
    if (!Number.isFinite(startAtEpochMs) || !Number.isFinite(endAtEpochMs) || endAtEpochMs <= startAtEpochMs) {
      return null;
    }
    const name = typeof raw.name === 'string' && raw.name.trim() ? raw.name.trim().slice(0, 120) : id;
    return {
      id,
      name,
      version,
      enabled: Boolean(raw.enabled),
      backgroundColorHex: sanitizeHexColor(raw.backgroundColorHex) || DEFAULT_BG_HEX,
      startAtEpochMs: Math.trunc(startAtEpochMs),
      endAtEpochMs: Math.trunc(endAtEpochMs),
      mobileAssetUrl: raw.mobileAssetUrl ?? null,
      mobileSha256: raw.mobileSha256 ?? null,
      mobilePrompt: typeof raw.mobilePrompt === 'string' && raw.mobilePrompt.trim()
        ? raw.mobilePrompt.trim().slice(0, MAX_PROMPT_LENGTH)
        : null,
      tvAssetUrl: raw.tvAssetUrl ?? null,
      tvSha256: raw.tvSha256 ?? null,
      tvPrompt: typeof raw.tvPrompt === 'string' && raw.tvPrompt.trim()
        ? raw.tvPrompt.trim().slice(0, MAX_PROMPT_LENGTH)
        : null,
      createdAtEpochMs: Number.isFinite(Number(raw.createdAtEpochMs))
        ? Math.trunc(Number(raw.createdAtEpochMs))
        : Math.trunc(fallbackNowMs),
      updatedAtEpochMs: Number.isFinite(Number(raw.updatedAtEpochMs))
        ? Math.trunc(Number(raw.updatedAtEpochMs))
        : Math.trunc(fallbackNowMs)
    };
  }

  function readCampaigns(nowMs = Date.now()) {
    try {
      if (fs.existsSync(campaignsPath)) {
        const parsed = JSON.parse(fs.readFileSync(campaignsPath, 'utf8'));
        const list = Array.isArray(parsed?.campaigns)
          ? parsed.campaigns
          : (Array.isArray(parsed) ? parsed : []);
        return list.map((item) => normalizePersistedCampaign(item, nowMs)).filter(Boolean);
      }
    } catch {
      // Fall through to legacy migration
    }

    // Seamless one-time migration from legacy single-campaign splash_manifest.json
    const legacyManifest = readSplashManifest();
    if (!legacyManifest) return [];
    const imported = [];
    if (Array.isArray(legacyManifest.campaigns) && legacyManifest.campaigns.length > 0) {
      for (const c of legacyManifest.campaigns) {
        const norm = normalizePersistedCampaign(c, nowMs);
        if (norm) imported.push(norm);
      }
    } else {
      const norm = normalizePersistedCampaign(legacyManifest, nowMs);
      if (norm) imported.push(norm);
    }
    if (imported.length > 0) {
      writeCampaignsAtomic(imported, nowMs);
    }
    return imported;
  }

  function writeCampaignsAtomic(campaigns, nowMs = Date.now()) {
    writeJsonAtomic(campaignsPath, {
      schemaVersion: 2,
      updatedAtEpochMs: Math.trunc(nowMs),
      campaigns
    });
  }

  function writeManifestAtomic(manifest) {
    writeJsonAtomic(manifestPath, manifest);
  }

  function computeCampaignStatus(campaign, nowMs = Date.now()) {
    if (!campaign) return 'UNCONFIGURED';
    if (!campaign.enabled) return 'DISABLED';
    const start = Number(campaign.startAtEpochMs);
    const end = Number(campaign.endAtEpochMs);
    if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start) return 'UNCONFIGURED';
    if (nowMs < start) return 'SCHEDULED';
    if (nowMs > end) return 'EXPIRED';
    return 'ACTIVE';
  }

  function computeStatus(manifestOrCampaign, nowMs = Date.now()) {
    return computeCampaignStatus(manifestOrCampaign, nowMs);
  }

  function toPublicCampaignEntry(c) {
    return {
      id: c.id,
      name: c.name,
      version: c.version,
      enabled: c.enabled,
      backgroundColorHex: c.backgroundColorHex,
      startAtEpochMs: c.startAtEpochMs,
      endAtEpochMs: c.endAtEpochMs,
      mobileAssetUrl: c.mobileAssetUrl,
      mobileSha256: c.mobileSha256,
      tvAssetUrl: c.tvAssetUrl,
      tvSha256: c.tvSha256
    };
  }

  function buildPublicManifest(campaigns, nowMs = Date.now()) {
    const publishable = campaigns
      .filter((c) => c.enabled && c.endAtEpochMs >= nowMs)
      .sort((a, b) => a.startAtEpochMs - b.startAtEpochMs);

    const active = publishable.find((c) => nowMs >= c.startAtEpochMs && nowMs <= c.endAtEpochMs) || null;
    const nextUpcoming = publishable.find((c) => c.startAtEpochMs > nowMs) || null;
    const primary = active || nextUpcoming || null;

    const existingManifest = readSplashManifest();
    const maxVersion = Math.max(
      1,
      Number.isInteger(existingManifest?.version) ? existingManifest.version : 0,
      ...campaigns.map((c) => (Number.isInteger(c.version) ? c.version : 0))
    );

    if (primary) {
      return {
        schemaVersion: 2,
        generatedAtEpochMs: Math.trunc(nowMs),
        version: primary.version,
        id: primary.id,
        enabled: true,
        backgroundColorHex: primary.backgroundColorHex,
        startAtEpochMs: primary.startAtEpochMs,
        endAtEpochMs: primary.endAtEpochMs,
        mobileAssetUrl: primary.mobileAssetUrl,
        mobileSha256: primary.mobileSha256,
        tvAssetUrl: primary.tvAssetUrl,
        tvSha256: primary.tvSha256,
        campaigns: publishable.map(toPublicCampaignEntry)
      };
    }

    // No active or future enabled campaigns: clients cleanly fall back to bundled default raw video.
    const latestReference = campaigns
      .slice()
      .sort((a, b) => b.updatedAtEpochMs - a.updatedAtEpochMs)[0] || null;

    return {
      schemaVersion: 2,
      generatedAtEpochMs: Math.trunc(nowMs),
      version: latestReference ? latestReference.version : maxVersion,
      id: latestReference ? latestReference.id : 'disabled',
      enabled: false,
      backgroundColorHex: latestReference?.backgroundColorHex || DEFAULT_BG_HEX,
      startAtEpochMs: latestReference?.startAtEpochMs ?? Math.trunc(nowMs),
      endAtEpochMs: latestReference?.endAtEpochMs ?? Math.trunc(nowMs + 86_400_000),
      mobileAssetUrl: latestReference?.mobileAssetUrl ?? null,
      mobileSha256: latestReference?.mobileSha256 ?? null,
      tvAssetUrl: latestReference?.tvAssetUrl ?? null,
      tvSha256: latestReference?.tvSha256 ?? null,
      campaigns: []
    };
  }

  function syncPublicManifest(campaigns, nowMs = Date.now()) {
    const manifest = buildPublicManifest(campaigns, nowMs);
    writeManifestAtomic(manifest);
    return manifest;
  }

  function collectReferencedFilenames(campaigns) {
    const keepNames = new Set();
    for (const c of campaigns) {
      const m = extractFilenameFromUrl(c.mobileAssetUrl);
      if (m) keepNames.add(m);
      const t = extractFilenameFromUrl(c.tvAssetUrl);
      if (t) keepNames.add(t);
    }
    return keepNames;
  }

  function cleanupUnreferencedFiles(keepNames) {
    if (!fs.existsSync(splashDir)) return;
    const entries = fs.readdirSync(splashDir, { withFileTypes: true });
    for (const entry of entries) {
      if (!entry.isFile()) continue;
      if (keepNames.has(entry.name)) continue;
      if (STAGING_FILE_REGEX.test(entry.name)) continue;
      try {
        fs.unlinkSync(path.join(splashDir, entry.name));
      } catch {
        // Ignore cleanup failures for transient files
      }
    }
  }

  function cleanupStaleStaging(maxAgeMs = 60 * 60 * 1000, nowMs = Date.now()) {
    if (!fs.existsSync(splashDir)) return 0;
    let removed = 0;
    for (const entry of fs.readdirSync(splashDir, { withFileTypes: true })) {
      if (!entry.isFile() || !STAGING_FILE_REGEX.test(entry.name)) continue;
      const fullPath = path.join(splashDir, entry.name);
      try {
        const stat = fs.statSync(fullPath);
        if (nowMs - stat.mtimeMs > maxAgeMs) {
          fs.unlinkSync(fullPath);
          removed += 1;
        }
      } catch {
        // Ignore race with concurrent deletion
      }
    }
    return removed;
  }

  async function describeVariant(variant, record) {
    const urlField = variant === 'tv' ? 'tvAssetUrl' : 'mobileAssetUrl';
    const shaField = variant === 'tv' ? 'tvSha256' : 'mobileSha256';
    const url = record?.[urlField] ?? null;
    const sha256 = record?.[shaField] ?? null;
    if (!url || !sha256) return null;

    const filename = extractFilenameFromUrl(url);
    let exists = false;
    let sizeBytes = null;
    let probe = null;
    if (filename) {
      const fullPath = path.join(splashDir, filename);
      if (fs.existsSync(fullPath)) {
        const stat = fs.statSync(fullPath);
        if (stat.isFile()) {
          exists = true;
          sizeBytes = stat.size;
          probe = await probeVideo(fullPath);
        }
      }
    }
    return {
      variant,
      filename,
      url,
      sha256,
      exists,
      sizeBytes,
      probe,
      previewUrl: filename && exists ? `/api/splash/media/${encodeURIComponent(filename)}` : null
    };
  }

  function sortCampaignsForDisplay(describedCampaigns) {
    const priority = { ACTIVE: 0, SCHEDULED: 1, DISABLED: 2, EXPIRED: 3, UNCONFIGURED: 4 };
    return describedCampaigns.slice().sort((a, b) => {
      const pa = priority[a.status] ?? 9;
      const pb = priority[b.status] ?? 9;
      if (pa !== pb) return pa - pb;
      if (a.status === 'EXPIRED') return b.endAtEpochMs - a.endAtEpochMs;
      return a.startAtEpochMs - b.startAtEpochMs;
    });
  }

  async function describeCampaign(campaign, nowMs = Date.now()) {
    const [mobile, tv] = await Promise.all([
      describeVariant('mobile', campaign),
      describeVariant('tv', campaign)
    ]);
    return {
      ...campaign,
      status: computeCampaignStatus(campaign, nowMs),
      assets: { mobile, tv }
    };
  }

  function computeGlobalStatus(describedCampaigns) {
    if (describedCampaigns.length === 0) return 'UNCONFIGURED';
    if (describedCampaigns.some((c) => c.status === 'ACTIVE')) return 'ACTIVE';
    if (describedCampaigns.some((c) => c.status === 'SCHEDULED')) return 'SCHEDULED';
    if (describedCampaigns.some((c) => c.status === 'EXPIRED')) return 'EXPIRED';
    return 'DISABLED';
  }

  async function getStateUnlocked(nowMs = Date.now()) {
    ensureSplashDir();
    const rawCampaigns = readCampaigns(nowMs);
    let manifest = readSplashManifest();

    // Keep legacy top-level fields in splash_manifest.json fresh if time crossed into a new campaign.
    if (rawCampaigns.length > 0 && manifest) {
      const expected = buildPublicManifest(rawCampaigns, nowMs);
      if (
        manifest.schemaVersion !== expected.schemaVersion ||
        manifest.id !== expected.id ||
        manifest.enabled !== expected.enabled ||
        (manifest.campaigns?.length ?? -1) !== expected.campaigns.length
      ) {
        writeManifestAtomic(expected);
        manifest = expected;
      }
    }

    const described = sortCampaignsForDisplay(
      await Promise.all(rawCampaigns.map((c) => describeCampaign(c, nowMs)))
    );

    const activeCampaign = described.find((c) => c.status === 'ACTIVE') || null;
    const nextCampaign = described.find((c) => c.status === 'SCHEDULED') || null;
    const featured = activeCampaign || nextCampaign || described[0] || null;

    const assets = featured
      ? featured.assets
      : {
          mobile: await describeVariant('mobile', manifest),
          tv: await describeVariant('tv', manifest)
        };

    return {
      status: described.length > 0 ? computeGlobalStatus(described) : computeStatus(manifest, nowMs),
      activeCampaignId: activeCampaign?.id ?? null,
      nextCampaignId: nextCampaign?.id ?? null,
      serverTimeMs: nowMs,
      publicBaseUrl: baseUrl,
      manifestUrl: baseUrl ? `${baseUrl}/splash_manifest.json` : null,
      defaultBackgroundColorHex: DEFAULT_BG_HEX,
      maxUploadBytes: MAX_UPLOAD_BYTES,
      manifest,
      campaigns: described,
      assets,
      apkHealth: readApkHealth()
    };
  }

  function stageUploadStream(variant, readableStream) {
    if (variant !== 'mobile' && variant !== 'tv') {
      throw new HttpError(400, 'Variante inválida. Use "mobile" o "tv".');
    }
    ensureSplashDir();
    const token = crypto.randomBytes(4).toString('hex');
    const stagedName = `.staging_${variant}_${Date.now()}_${token}.mp4`;
    const stagedPath = path.join(splashDir, stagedName);

    return new Promise((resolve, reject) => {
      const hash = crypto.createHash('sha256');
      const writeStream = fs.createWriteStream(stagedPath, { mode: 0o644 });
      let totalBytes = 0;
      let headerBuf = Buffer.alloc(0);
      let headerChecked = false;
      let settled = false;

      const fail = (err) => {
        if (settled) return;
        settled = true;
        try {
          readableStream.unpipe?.(writeStream);
          readableStream.resume?.();
        } catch {
          // ignore
        }
        writeStream.destroy();
        try {
          if (fs.existsSync(stagedPath)) fs.unlinkSync(stagedPath);
        } catch {
          // ignore
        }
        reject(err);
      };

      writeStream.on('error', () => fail(new HttpError(500, 'Error escribiendo el archivo en el servidor.')));
      readableStream.on('error', () => fail(new HttpError(400, 'La carga del archivo se interrumpió.')));
      readableStream.on('aborted', () => fail(new HttpError(400, 'Carga cancelada por el cliente.')));

      readableStream.on('data', (chunk) => {
        if (settled) return;
        const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
        totalBytes += buf.length;
        if (totalBytes > MAX_UPLOAD_BYTES) {
          fail(new HttpError(413, `El archivo supera el límite máximo de ${MAX_UPLOAD_BYTES / (1024 * 1024)} MB.`));
          return;
        }
        if (!headerChecked) {
          headerBuf = Buffer.concat([headerBuf, buf]);
          if (headerBuf.length >= 12) {
            headerChecked = true;
            if (!hasMp4MagicBytes(headerBuf)) {
              fail(new HttpError(400, 'El archivo no es un contenedor MP4 válido (falta cabecera "ftyp").'));
              return;
            }
          }
        }
        hash.update(buf);
        writeStream.write(buf);
      });

      readableStream.on('end', () => {
        if (settled) return;
        if (!headerChecked || totalBytes < 12) {
          fail(new HttpError(400, 'El archivo está vacío o no es un MP4 válido.'));
          return;
        }
        writeStream.end(async () => {
          if (settled) return;
          settled = true;
          try {
            fs.chmodSync(stagedPath, 0o644);
          } catch {
            // ignore
          }
          const sha256 = hash.digest('hex');
          const probe = await probeVideo(stagedPath);
          resolve({
            stagedFile: stagedName,
            variant,
            sizeBytes: totalBytes,
            sha256,
            probe,
            previewUrl: `/api/splash/media/${encodeURIComponent(stagedName)}`
          });
        });
      });
    });
  }

  async function preparePublishedVariant({
    variant,
    action,
    stagedFile,
    id,
    version,
    existingRecord
  }) {
    const resolvedAction = action || 'keep';
    const urlField = variant === 'tv' ? 'tvAssetUrl' : 'mobileAssetUrl';
    const shaField = variant === 'tv' ? 'tvSha256' : 'mobileSha256';

    if (resolvedAction === 'clear') {
      return { action: 'clear', url: null, sha256: null, stagedPath: null, targetPath: null };
    }

    if (resolvedAction === 'keep') {
      const existingUrl = existingRecord?.[urlField] ?? null;
      const existingSha = existingRecord?.[shaField] ?? null;
      if (!existingUrl || !existingSha) {
        return { action: 'keep', url: null, sha256: null, stagedPath: null, targetPath: null };
      }
      const existingName = extractFilenameFromUrl(existingUrl);
      if (!existingName || !fs.existsSync(path.join(splashDir, existingName))) {
        throw new HttpError(
          400,
          `El archivo actual para "${variant}" no existe en disco; subí un nuevo MP4 o quitá la variante.`
        );
      }
      return { action: 'keep', url: existingUrl, sha256: existingSha, stagedPath: null, targetPath: null };
    }

    if (resolvedAction === 'replace') {
      if (!stagedFile || !STAGING_FILE_REGEX.test(stagedFile)) {
        throw new HttpError(400, `Falta archivo temporal válido para la variante "${variant}".`);
      }
      if (!stagedFile.startsWith(`.staging_${variant}_`)) {
        throw new HttpError(400, `El archivo temporal no corresponde a la variante "${variant}".`);
      }
      const stagedPath = resolveSafeSplashFile(stagedFile, { allowStaging: true });
      if (!fs.existsSync(stagedPath)) {
        throw new HttpError(400, `El archivo temporal para "${variant}" expiró o no existe.`);
      }
      const sha256 = await computeFileSha256(stagedPath);
      const targetName = `${id}_v${version}_${variant}.mp4`;
      const targetPath = resolveSafeSplashFile(targetName);
      const assetUrl = baseUrl ? `${baseUrl}/splash/${targetName}` : `/splash/${targetName}`;
      return { action: 'replace', url: assetUrl, sha256, stagedPath, targetPath };
    }

    throw new HttpError(400, `Acción inválida para "${variant}": ${resolvedAction}`);
  }

  function commitPublishedVariant(plan) {
    if (plan.action !== 'replace' || !plan.stagedPath || !plan.targetPath) {
      return;
    }
    if (fs.existsSync(plan.targetPath)) {
      fs.unlinkSync(plan.targetPath);
    }
    fs.renameSync(plan.stagedPath, plan.targetPath);
    fs.chmodSync(plan.targetPath, 0o644);
  }

  function validateCampaignPayload(payload, { fixedId = null, existingCampaign = null } = {}) {
    if (!payload || typeof payload !== 'object') {
      throw new HttpError(400, 'Payload JSON inválido.');
    }

    const id = fixedId !== null
      ? fixedId
      : (typeof payload.id === 'string' ? payload.id.trim() : '');
    if (!SLUG_REGEX.test(id)) {
      throw new HttpError(400, 'El ID debe contener solo letras, números, "-" o "_" (1–64 caracteres).');
    }

    const rawName = typeof payload.name === 'string' ? payload.name.trim() : '';
    const name = (rawName || existingCampaign?.name || id).slice(0, 120);

    const version = Number(payload.version ?? (existingCampaign ? existingCampaign.version + 1 : 1));
    if (!Number.isInteger(version) || version < 1) {
      throw new HttpError(400, 'La versión debe ser un número entero >= 1.');
    }

    const enabled = payload.enabled !== undefined
      ? Boolean(payload.enabled)
      : (existingCampaign ? Boolean(existingCampaign.enabled) : true);

    const rawBg = payload.backgroundColorHex;
    let backgroundColorHex = existingCampaign?.backgroundColorHex || DEFAULT_BG_HEX;
    if (rawBg !== undefined && rawBg !== null && String(rawBg).trim() !== '') {
      const sanitized = sanitizeHexColor(rawBg);
      if (!sanitized) {
        throw new HttpError(400, 'Color de fondo inválido. Usá formato #RRGGBB o #AARRGGBB.');
      }
      backgroundColorHex = sanitized;
    }

    const startAtEpochMs = Number(payload.startAtEpochMs);
    const endAtEpochMs = Number(payload.endAtEpochMs);
    if (!Number.isFinite(startAtEpochMs) || !Number.isFinite(endAtEpochMs)) {
      throw new HttpError(400, 'Las fechas de inicio y fin son obligatorias.');
    }
    if (endAtEpochMs <= startAtEpochMs) {
      throw new HttpError(400, 'La fecha de fin debe ser posterior a la fecha de inicio.');
    }

    const mobilePrompt = payload.mobilePrompt !== undefined
      ? sanitizePromptText(payload.mobilePrompt)
      : (existingCampaign?.mobilePrompt ?? null);
    const tvPrompt = payload.tvPrompt !== undefined
      ? sanitizePromptText(payload.tvPrompt)
      : (existingCampaign?.tvPrompt ?? null);

    return {
      id,
      name,
      version,
      enabled,
      backgroundColorHex,
      startAtEpochMs: Math.trunc(startAtEpochMs),
      endAtEpochMs: Math.trunc(endAtEpochMs),
      mobilePrompt,
      tvPrompt
    };
  }

  function resolveOverlapsOrThrow(
    campaigns,
    { excludeId, startAtEpochMs, endAtEpochMs, enabled, forceOverride = false, nowMs = Date.now() }
  ) {
    if (!enabled) {
      return { campaigns: campaigns.slice(), overridden: [] };
    }
    const conflicts = findAllOverlappingCampaigns(campaigns, {
      excludeId,
      startAtEpochMs,
      endAtEpochMs
    });
    if (conflicts.length === 0) {
      return { campaigns: campaigns.slice(), overridden: [] };
    }

    if (!forceOverride) {
      const first = conflicts[0];
      const label = first.name && first.name !== first.id
        ? `"${first.name}" (${first.id})`
        : `"${first.id}"`;
      const serializeConflict = (c) => ({
        id: c.id,
        name: c.name,
        status: computeCampaignStatus(c, nowMs),
        startAtEpochMs: c.startAtEpochMs,
        endAtEpochMs: c.endAtEpochMs
      });
      throw new HttpError(
        409,
        `Las fechas se solapan con la campaña ${label} (${formatUtcRange(first.startAtEpochMs, first.endAtEpochMs)}). Solo puede haber una campaña activa a la vez.`,
        {
          conflict: serializeConflict(first),
          conflicts: conflicts.map(serializeConflict)
        }
      );
    }

    // Force override: resolve every conflicting enabled campaign atomically so zero overlap remains.
    // - If a conflicting campaign started at least 2 ms before the new start (so newStart - 1 > its start): truncate its end to (newStart - 1).
    // - Otherwise (truncation would yield a zero-length window): pause it (enabled = false), preserving its videos & dates.
    const conflictIds = new Set(conflicts.map((c) => c.id));
    const overridden = [];
    const resolved = campaigns.map((c) => {
      if (!conflictIds.has(c.id)) return c;
      if (c.startAtEpochMs < startAtEpochMs - 1) {
        const truncatedEnd = startAtEpochMs - 1;
        overridden.push({
          id: c.id,
          name: c.name,
          resolution: 'truncated',
          previousEndAtEpochMs: c.endAtEpochMs,
          newEndAtEpochMs: truncatedEnd
        });
        return {
          ...c,
          endAtEpochMs: truncatedEnd,
          version: c.version + 1,
          updatedAtEpochMs: Math.trunc(nowMs)
        };
      }
      overridden.push({
        id: c.id,
        name: c.name,
        resolution: 'paused',
        previousEndAtEpochMs: c.endAtEpochMs
      });
      return {
        ...c,
        enabled: false,
        version: c.version + 1,
        updatedAtEpochMs: Math.trunc(nowMs)
      };
    });

    return { campaigns: resolved, overridden };
  }

  async function upsertCampaignInternal({
    payload,
    mode = 'upsert', // 'create' | 'update' | 'upsert'
    targetId = null,
    nowMs = Date.now()
  }) {
    ensureSplashDir();
    const campaigns = readCampaigns(nowMs);
    const lookupId = targetId ?? (typeof payload?.id === 'string' ? payload.id.trim() : '');
    const existingIndex = campaigns.findIndex((c) => c.id === lookupId);
    const existingCampaign = existingIndex >= 0 ? campaigns[existingIndex] : null;

    if (mode === 'create' && existingCampaign) {
      throw new HttpError(409, `Ya existe una campaña con el ID "${lookupId}". Elegí otro ID o editá la existente.`);
    }
    if (mode === 'update' && !existingCampaign) {
      throw new HttpError(404, `No se encontró la campaña "${lookupId}".`);
    }

    const validated = validateCampaignPayload(payload, {
      fixedId: mode === 'update' ? targetId : null,
      existingCampaign
    });

    const { campaigns: resolvedCampaigns, overridden } = resolveOverlapsOrThrow(campaigns, {
      excludeId: existingCampaign?.id ?? null,
      startAtEpochMs: validated.startAtEpochMs,
      endAtEpochMs: validated.endAtEpochMs,
      enabled: validated.enabled,
      forceOverride: Boolean(payload.forceOverride),
      nowMs
    });

    // Prepare both variants BEFORE committing either so failures remain atomic.
    const mobileResult = await preparePublishedVariant({
      variant: 'mobile',
      action: payload.mobileAction,
      stagedFile: payload.mobileStagedFile,
      id: validated.id,
      version: validated.version,
      existingRecord: existingCampaign
    });
    const tvResult = await preparePublishedVariant({
      variant: 'tv',
      action: payload.tvAction,
      stagedFile: payload.tvStagedFile,
      id: validated.id,
      version: validated.version,
      existingRecord: existingCampaign
    });

    commitPublishedVariant(mobileResult);
    commitPublishedVariant(tvResult);

    const record = {
      id: validated.id,
      name: validated.name,
      version: validated.version,
      enabled: validated.enabled,
      backgroundColorHex: validated.backgroundColorHex,
      startAtEpochMs: validated.startAtEpochMs,
      endAtEpochMs: validated.endAtEpochMs,
      mobileAssetUrl: mobileResult.url,
      mobileSha256: mobileResult.sha256,
      mobilePrompt: validated.mobilePrompt,
      tvAssetUrl: tvResult.url,
      tvSha256: tvResult.sha256,
      tvPrompt: validated.tvPrompt,
      createdAtEpochMs: existingCampaign?.createdAtEpochMs ?? Math.trunc(nowMs),
      updatedAtEpochMs: Math.trunc(nowMs)
    };

    const nextCampaigns = resolvedCampaigns.slice();
    if (existingIndex >= 0) {
      nextCampaigns[existingIndex] = record;
    } else {
      nextCampaigns.push(record);
    }

    writeCampaignsAtomic(nextCampaigns, nowMs);
    syncPublicManifest(nextCampaigns, nowMs);
    cleanupUnreferencedFiles(collectReferencedFilenames(nextCampaigns));

    const nextState = await getStateUnlocked(nowMs);
    return overridden.length > 0
      ? { ...nextState, overriddenCampaigns: overridden }
      : nextState;
  }

  async function reactivateCampaignUnlocked(targetId, payload, nowMs = Date.now()) {
    ensureSplashDir();
    const campaigns = readCampaigns(nowMs);
    const existing = campaigns.find((c) => c.id === targetId);
    if (!existing) {
      throw new HttpError(404, `No se encontró la campaña "${targetId}".`);
    }
    const requestedVersion = Number(payload?.version);
    const nextVersion = Number.isInteger(requestedVersion) && requestedVersion > existing.version
      ? requestedVersion
      : existing.version + 1;

    return upsertCampaignInternal({
      mode: 'update',
      targetId,
      nowMs,
      payload: {
        ...payload,
        id: existing.id,
        name: payload?.name ?? existing.name,
        version: nextVersion,
        enabled: payload?.enabled !== undefined ? Boolean(payload.enabled) : true,
        backgroundColorHex: payload?.backgroundColorHex ?? existing.backgroundColorHex,
        mobilePrompt: payload?.mobilePrompt !== undefined ? payload.mobilePrompt : existing.mobilePrompt,
        tvPrompt: payload?.tvPrompt !== undefined ? payload.tvPrompt : existing.tvPrompt,
        mobileAction: payload?.mobileAction || 'keep',
        tvAction: payload?.tvAction || 'keep'
      }
    });
  }

  async function toggleCampaignUnlocked(targetId, enabled, { forceOverride = false, nowMs = Date.now() } = {}) {
    ensureSplashDir();
    const campaigns = readCampaigns(nowMs);
    const index = campaigns.findIndex((c) => c.id === targetId);
    if (index < 0) {
      throw new HttpError(404, `No se encontró la campaña "${targetId}".`);
    }
    const target = campaigns[index];
    const nextEnabled = Boolean(enabled);

    const { campaigns: resolvedCampaigns, overridden } = resolveOverlapsOrThrow(campaigns, {
      excludeId: target.id,
      startAtEpochMs: target.startAtEpochMs,
      endAtEpochMs: target.endAtEpochMs,
      enabled: nextEnabled,
      forceOverride: Boolean(forceOverride),
      nowMs
    });

    const updated = {
      ...target,
      enabled: nextEnabled,
      version: target.version + 1,
      updatedAtEpochMs: Math.trunc(nowMs)
    };
    const nextCampaigns = resolvedCampaigns.slice();
    nextCampaigns[index] = updated;

    writeCampaignsAtomic(nextCampaigns, nowMs);
    syncPublicManifest(nextCampaigns, nowMs);
    const nextState = await getStateUnlocked(nowMs);
    return overridden.length > 0
      ? { ...nextState, overriddenCampaigns: overridden }
      : nextState;
  }

  async function deleteCampaignUnlocked(targetId, nowMs = Date.now()) {
    ensureSplashDir();
    const campaigns = readCampaigns(nowMs);
    const index = campaigns.findIndex((c) => c.id === targetId);
    if (index < 0) {
      throw new HttpError(404, `No se encontró la campaña "${targetId}".`);
    }
    const nextCampaigns = campaigns.filter((c) => c.id !== targetId);
    writeCampaignsAtomic(nextCampaigns, nowMs);
    syncPublicManifest(nextCampaigns, nowMs);
    cleanupUnreferencedFiles(collectReferencedFilenames(nextCampaigns));
    return getStateUnlocked(nowMs);
  }

  /** Backward-compatible upsert endpoint used by legacy callers. */
  function publishManifest(payload, nowMs = Date.now()) {
    return withWriteLock(() => upsertCampaignInternal({ payload, mode: 'upsert', nowMs }));
  }

  /** Backward-compatible disable action: disables the active (or latest enabled) campaign. */
  async function disableSplashUnlocked(nowMs = Date.now()) {
    ensureSplashDir();
    const campaigns = readCampaigns(nowMs);
    if (campaigns.length === 0) {
      const disabledManifest = buildPublicManifest([], nowMs);
      writeManifestAtomic(disabledManifest);
      return getStateUnlocked(nowMs);
    }

    const active = campaigns.find((c) => computeCampaignStatus(c, nowMs) === 'ACTIVE');
    const target = active || campaigns.find((c) => c.enabled) || campaigns[0];
    if (target.enabled) {
      return toggleCampaignUnlocked(target.id, false, { nowMs });
    }
    syncPublicManifest(campaigns, nowMs);
    return getStateUnlocked(nowMs);
  }

  function getState(nowMs = Date.now()) {
    return withWriteLock(() => getStateUnlocked(nowMs));
  }

  function createCampaign(payload, nowMs = Date.now()) {
    return withWriteLock(() => upsertCampaignInternal({ payload, mode: 'create', nowMs }));
  }

  function updateCampaign(targetId, payload, nowMs = Date.now()) {
    return withWriteLock(() => upsertCampaignInternal({ payload, mode: 'update', targetId, nowMs }));
  }

  function reactivateCampaign(targetId, payload, nowMs = Date.now()) {
    return withWriteLock(() => reactivateCampaignUnlocked(targetId, payload, nowMs));
  }

  function toggleCampaign(targetId, enabled, opts = {}) {
    return withWriteLock(() => toggleCampaignUnlocked(targetId, enabled, opts));
  }

  function deleteCampaign(targetId, nowMs = Date.now()) {
    return withWriteLock(() => deleteCampaignUnlocked(targetId, nowMs));
  }

  function disableSplash(nowMs = Date.now()) {
    return withWriteLock(() => disableSplashUnlocked(nowMs));
  }

  return {
    dataDir: normalizedDataDir,
    splashDir,
    manifestPath,
    campaignsPath,
    ensureSplashDir,
    resolveSafeSplashFile,
    readApkHealth,
    readSplashManifest,
    readCampaigns,
    computeStatus,
    computeCampaignStatus,
    getState,
    stageUploadStream,
    createCampaign,
    updateCampaign,
    reactivateCampaign,
    toggleCampaign,
    deleteCampaign,
    publishManifest,
    disableSplash,
    cleanupStaleStaging
  };
}
