import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const execFileAsync = promisify(execFile);

export const MAX_UPLOAD_BYTES = 15 * 1024 * 1024;
export const DEFAULT_BG_HEX = '#6CE00E';
export const SLUG_REGEX = /^[A-Za-z0-9_-]{1,64}$/;
export const HEX_COLOR_REGEX = /^#([A-Fa-f0-9]{6}|[A-Fa-f0-9]{8})$/;
export const SAFE_MP4_NAME_REGEX = /^[A-Za-z0-9._-]+\.mp4$/;
export const STAGING_FILE_REGEX = /^\.staging_(mobile|tv)_\d+_[a-f0-9]{8}\.mp4$/;

export class HttpError extends Error {
  constructor(statusCode, message) {
    super(message);
    this.name = 'HttpError';
    this.statusCode = statusCode;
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

export function extractFilenameFromUrl(url) {
  if (typeof url !== 'string' || !url.trim()) return null;
  try {
    const parsed = new URL(url.trim());
    const base = path.posix.basename(parsed.pathname);
    return SAFE_MP4_NAME_REGEX.test(base) ? base : null;
  } catch {
    return null;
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

function parseFrameRate(rawRate) {
  if (typeof rawRate !== 'string' || !rawRate.includes('/')) return null;
  const [num, den] = rawRate.split('/').map(Number);
  if (!Number.isFinite(num) || !Number.isFinite(den) || den === 0) return null;
  return Math.round((num / den) * 100) / 100;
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
  const manifestTmpPath = path.join(normalizedDataDir, 'splash_manifest.json.tmp');
  const apkManifestPath = path.join(normalizedDataDir, 'manifest.json');
  const baseUrl = String(publicBaseUrl || '').trim().replace(/\/+$/, '');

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

  function computeStatus(manifest, nowMs = Date.now()) {
    if (!manifest) return 'UNCONFIGURED';
    if (!manifest.enabled) return 'DISABLED';
    const start = Number(manifest.startAtEpochMs);
    const end = Number(manifest.endAtEpochMs);
    if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start) return 'UNCONFIGURED';
    if (nowMs < start) return 'SCHEDULED';
    if (nowMs > end) return 'EXPIRED';
    return 'ACTIVE';
  }

  async function describeActiveVariant(variant, manifest) {
    const urlField = variant === 'tv' ? 'tvAssetUrl' : 'mobileAssetUrl';
    const shaField = variant === 'tv' ? 'tvSha256' : 'mobileSha256';
    const url = manifest?.[urlField] ?? null;
    const sha256 = manifest?.[shaField] ?? null;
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

  async function getState(nowMs = Date.now()) {
    ensureSplashDir();
    const manifest = readSplashManifest();
    const [mobileAsset, tvAsset] = await Promise.all([
      describeActiveVariant('mobile', manifest),
      describeActiveVariant('tv', manifest)
    ]);
    return {
      status: computeStatus(manifest, nowMs),
      serverTimeMs: nowMs,
      publicBaseUrl: baseUrl,
      manifestUrl: baseUrl ? `${baseUrl}/splash_manifest.json` : null,
      defaultBackgroundColorHex: DEFAULT_BG_HEX,
      maxUploadBytes: MAX_UPLOAD_BYTES,
      manifest,
      assets: {
        mobile: mobileAsset,
        tv: tvAsset
      },
      apkHealth: readApkHealth()
    };
  }

  function writeManifestAtomic(manifest) {
    fs.mkdirSync(normalizedDataDir, { recursive: true, mode: 0o755 });
    const serialized = `${JSON.stringify(manifest, null, 2)}\n`;
    fs.writeFileSync(manifestTmpPath, serialized, { encoding: 'utf8', mode: 0o644 });
    fs.chmodSync(manifestTmpPath, 0o644);
    fs.renameSync(manifestTmpPath, manifestPath);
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
    existingManifest
  }) {
    const resolvedAction = action || 'keep';
    const urlField = variant === 'tv' ? 'tvAssetUrl' : 'mobileAssetUrl';
    const shaField = variant === 'tv' ? 'tvSha256' : 'mobileSha256';

    if (resolvedAction === 'clear') {
      return { action: 'clear', url: null, sha256: null, keepName: null, stagedPath: null, targetPath: null };
    }

    if (resolvedAction === 'keep') {
      const existingUrl = existingManifest?.[urlField] ?? null;
      const existingSha = existingManifest?.[shaField] ?? null;
      if (!existingUrl || !existingSha) {
        return { action: 'keep', url: null, sha256: null, keepName: null, stagedPath: null, targetPath: null };
      }
      const existingName = extractFilenameFromUrl(existingUrl);
      if (!existingName || !fs.existsSync(path.join(splashDir, existingName))) {
        throw new HttpError(
          400,
          `El archivo actual para "${variant}" no existe en disco; subí un nuevo MP4 o quitá la variante.`
        );
      }
      return { action: 'keep', url: existingUrl, sha256: existingSha, keepName: existingName, stagedPath: null, targetPath: null };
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
      return { action: 'replace', url: assetUrl, sha256, keepName: targetName, stagedPath, targetPath };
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

  async function publishManifest(payload) {
    ensureSplashDir();
    if (!payload || typeof payload !== 'object') {
      throw new HttpError(400, 'Payload JSON inválido.');
    }

    const id = typeof payload.id === 'string' ? payload.id.trim() : '';
    if (!SLUG_REGEX.test(id)) {
      throw new HttpError(400, 'El ID debe contener solo letras, números, "-" o "_" (1–64 caracteres).');
    }

    const version = Number(payload.version);
    if (!Number.isInteger(version) || version < 1) {
      throw new HttpError(400, 'La versión debe ser un número entero >= 1.');
    }

    const enabled = Boolean(payload.enabled);
    const rawBg = payload.backgroundColorHex;
    let backgroundColorHex = DEFAULT_BG_HEX;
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

    const existingManifest = readSplashManifest();
    const mobileResult = await preparePublishedVariant({
      variant: 'mobile',
      action: payload.mobileAction,
      stagedFile: payload.mobileStagedFile,
      id,
      version,
      existingManifest
    });
    const tvResult = await preparePublishedVariant({
      variant: 'tv',
      action: payload.tvAction,
      stagedFile: payload.tvStagedFile,
      id,
      version,
      existingManifest
    });

    commitPublishedVariant(mobileResult);
    commitPublishedVariant(tvResult);

    const newManifest = {
      version,
      id,
      enabled,
      backgroundColorHex,
      startAtEpochMs: Math.trunc(startAtEpochMs),
      endAtEpochMs: Math.trunc(endAtEpochMs),
      mobileAssetUrl: mobileResult.url,
      mobileSha256: mobileResult.sha256,
      tvAssetUrl: tvResult.url,
      tvSha256: tvResult.sha256
    };

    writeManifestAtomic(newManifest);

    const keepNames = new Set();
    if (mobileResult.keepName) keepNames.add(mobileResult.keepName);
    if (tvResult.keepName) keepNames.add(tvResult.keepName);
    cleanupUnreferencedFiles(keepNames);

    return getState();
  }

  async function disableSplash(nowMs = Date.now()) {
    ensureSplashDir();
    const existing = readSplashManifest();
    const nextVersion = existing && Number.isInteger(existing.version) && existing.version >= 1
      ? existing.version + 1
      : 1;
    const startAtEpochMs = existing && Number.isFinite(existing.startAtEpochMs)
      ? existing.startAtEpochMs
      : nowMs;
    const endAtEpochMs = existing && Number.isFinite(existing.endAtEpochMs) && existing.endAtEpochMs > startAtEpochMs
      ? existing.endAtEpochMs
      : startAtEpochMs + 86_400_000;

    const disabledManifest = {
      version: nextVersion,
      id: existing?.id && SLUG_REGEX.test(existing.id) ? existing.id : 'disabled',
      enabled: false,
      backgroundColorHex: sanitizeHexColor(existing?.backgroundColorHex) || DEFAULT_BG_HEX,
      startAtEpochMs: Math.trunc(startAtEpochMs),
      endAtEpochMs: Math.trunc(endAtEpochMs),
      mobileAssetUrl: existing?.mobileAssetUrl ?? null,
      mobileSha256: existing?.mobileSha256 ?? null,
      tvAssetUrl: existing?.tvAssetUrl ?? null,
      tvSha256: existing?.tvSha256 ?? null
    };

    writeManifestAtomic(disabledManifest);
    return getState(nowMs);
  }

  return {
    dataDir: normalizedDataDir,
    splashDir,
    manifestPath,
    ensureSplashDir,
    resolveSafeSplashFile,
    readApkHealth,
    readSplashManifest,
    computeStatus,
    getState,
    stageUploadStream,
    publishManifest,
    disableSplash,
    cleanupStaleStaging
  };
}
