import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { afterEach, beforeEach, describe, it } from 'node:test';
import { createApp } from '../src/app.js';
import { MAX_UPLOAD_BYTES } from '../src/splashStore.js';

function makeMp4Buffer(payload = 'sample-video-payload') {
  const header = Buffer.from([
    0x00, 0x00, 0x00, 0x18,
    0x66, 0x74, 0x79, 0x70, // 'ftyp'
    0x69, 0x73, 0x6f, 0x6d, // 'isom'
    0x00, 0x00, 0x02, 0x00,
    0x69, 0x73, 0x6f, 0x6d,
    0x61, 0x76, 0x63, 0x31
  ]);
  return Buffer.concat([header, Buffer.from(payload, 'utf8')]);
}

function sha256Hex(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex');
}

describe('splash-admin HTTP API & storage isolation', () => {
  let tempDir;
  let server;
  let baseUrl;
  let cookie;

  const apkManifestContent = JSON.stringify({
    versionCode: 30438,
    versionName: '3.0.438-master-release',
    apkFileName: 'LaTorrentola-v3.0.438-release.apk',
    publishedAt: '2026-12-19T16:17:19Z'
  }, null, 2);
  const apkBinary = Buffer.from('FAKE-APK-BINARY-BYTES-MUST-STAY-IDENTICAL');
  const apkShaContent = `${sha256Hex(apkBinary)}  LaTorrentola-v3.0.438-release.apk\n`;

  beforeEach(async () => {
    tempDir = fs.mkdtempSync(path.join(os.tmpdir(), 'splash-admin-test-'));
    fs.writeFileSync(path.join(tempDir, 'manifest.json'), apkManifestContent, 'utf8');
    fs.writeFileSync(path.join(tempDir, 'LaTorrentola-v3.0.438-release.apk'), apkBinary);
    fs.writeFileSync(path.join(tempDir, 'LaTorrentola-v3.0.438-release.apk.sha256'), apkShaContent, 'utf8');

    server = createApp({
      dataDir: tempDir,
      publicBaseUrl: 'https://apks.example.com/apks',
      adminUser: 'martin',
      adminPassword: 'secret-password',
      sessionSecret: 'test-session-secret-0123456789abcdef',
      probeVideo: async () => ({
        width: 1280,
        height: 720,
        durationSec: 2.4,
        videoCodec: 'h264',
        pixFmt: 'yuv420p',
        audioCodec: 'aac',
        fps: 30,
        warnings: []
      })
    });

    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    const addr = server.address();
    baseUrl = `http://127.0.0.1:${addr.port}`;
    cookie = null;
  });

  afterEach(async () => {
    server.closeAllConnections?.();
    await new Promise((resolve) => server.close(resolve));
    fs.rmSync(tempDir, { recursive: true, force: true });
  });

  async function login() {
    const res = await fetch(`${baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'martin', password: 'secret-password' })
    });
    assert.equal(res.status, 200);
    const setCookie = res.headers.get('set-cookie');
    assert.ok(setCookie && setCookie.includes('splash_admin_session='));
    cookie = setCookie.split(';')[0];
  }

  function assertApkArtifactsUntouched() {
    assert.equal(fs.readFileSync(path.join(tempDir, 'manifest.json'), 'utf8'), apkManifestContent);
    assert.deepEqual(fs.readFileSync(path.join(tempDir, 'LaTorrentola-v3.0.438-release.apk')), apkBinary);
    assert.equal(fs.readFileSync(path.join(tempDir, 'LaTorrentola-v3.0.438-release.apk.sha256'), 'utf8'), apkShaContent);
  }

  it('rejects unauthenticated access to protected endpoints and validates login/logout', async () => {
    assert.equal((await fetch(`${baseUrl}/health`)).status, 200);
    assert.equal((await fetch(`${baseUrl}/api/splash/state`)).status, 401);
    assert.equal((await fetch(`${baseUrl}/api/splash/publish`, { method: 'POST' })).status, 401);

    const badLogin = await fetch(`${baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'martin', password: 'wrong' })
    });
    assert.equal(badLogin.status, 401);

    await login();
    const stateRes = await fetch(`${baseUrl}/api/splash/state`, { headers: { Cookie: cookie } });
    assert.equal(stateRes.status, 200);
    const state = await stateRes.json();
    assert.equal(state.status, 'UNCONFIGURED');
    assert.equal(state.apkHealth.versionCode, 30438);
    assert.equal(state.defaultBackgroundColorHex, '#6CE00E');

    const logoutRes = await fetch(`${baseUrl}/api/auth/logout`, {
      method: 'POST',
      headers: { Cookie: cookie }
    });
    assert.equal(logoutRes.status, 200);
    assert.ok(logoutRes.headers.get('set-cookie').includes('Max-Age=0'));
  });

  it('rejects non-MP4 uploads and oversized uploads without polluting splash/', async () => {
    await login();

    const notMp4Res = await fetch(`${baseUrl}/api/splash/upload/mobile`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
      body: Buffer.from('not a real mp4 file content at all')
    });
    assert.equal(notMp4Res.status, 400);

    const oversized = Buffer.alloc(MAX_UPLOAD_BYTES + 1024, 0x41);
    oversized.write('ftyp', 4, 'ascii');
    try {
      const tooBigRes = await fetch(`${baseUrl}/api/splash/upload/tv`, {
        method: 'POST',
        headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
        body: oversized
      });
      assert.equal(tooBigRes.status, 413);
    } catch {
      // On loopback, server destroying the socket after sending/aborting 413 is also acceptable
    }

    const splashEntries = fs.readdirSync(path.join(tempDir, 'splash'));
    assert.equal(splashEntries.length, 0);
    assertApkArtifactsUntouched();
  });

  it('uploads dual variants, publishes atomic manifest, cleans stale assets, and keeps APK files untouched', async () => {
    await login();
    const splashDir = path.join(tempDir, 'splash');
    fs.writeFileSync(path.join(splashDir, 'old_v0_mobile.mp4'), makeMp4Buffer('stale'));

    const mobileBytes = makeMp4Buffer('mobile-halloween-video');
    const tvBytes = makeMp4Buffer('tv-halloween-video');

    const upMobile = await (await fetch(`${baseUrl}/api/splash/upload/mobile`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
      body: mobileBytes
    })).json();
    assert.equal(upMobile.sha256, sha256Hex(mobileBytes));

    const upTv = await (await fetch(`${baseUrl}/api/splash/upload/tv`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
      body: tvBytes
    })).json();
    assert.equal(upTv.sha256, sha256Hex(tvBytes));

    const now = Date.now();
    const pubRes = await fetch(`${baseUrl}/api/splash/publish`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'halloween_2026',
        version: 1,
        enabled: true,
        backgroundColorHex: '#6ce00e',
        startAtEpochMs: now - 10_000,
        endAtEpochMs: now + 86_400_000,
        mobileAction: 'replace',
        mobileStagedFile: upMobile.stagedFile,
        tvAction: 'replace',
        tvStagedFile: upTv.stagedFile
      })
    });
    assert.equal(pubRes.status, 200);
    const pubState = await pubRes.json();
    assert.equal(pubState.status, 'ACTIVE');

    const diskManifest = JSON.parse(fs.readFileSync(path.join(tempDir, 'splash_manifest.json'), 'utf8'));
    assert.deepEqual(diskManifest, {
      version: 1,
      id: 'halloween_2026',
      enabled: true,
      backgroundColorHex: '#6CE00E',
      startAtEpochMs: Math.trunc(now - 10_000),
      endAtEpochMs: Math.trunc(now + 86_400_000),
      mobileAssetUrl: 'https://apks.example.com/apks/splash/halloween_2026_v1_mobile.mp4',
      mobileSha256: sha256Hex(mobileBytes),
      tvAssetUrl: 'https://apks.example.com/apks/splash/halloween_2026_v1_tv.mp4',
      tvSha256: sha256Hex(tvBytes)
    });

    const files = fs.readdirSync(splashDir).sort();
    assert.deepEqual(files, ['halloween_2026_v1_mobile.mp4', 'halloween_2026_v1_tv.mp4']);

    // Range streaming check
    const rangeRes = await fetch(`${baseUrl}/api/splash/media/halloween_2026_v1_mobile.mp4`, {
      headers: { Cookie: cookie, Range: 'bytes=0-7' }
    });
    assert.equal(rangeRes.status, 206);
    assert.equal(rangeRes.headers.get('content-range'), `bytes 0-7/${mobileBytes.length}`);
    const rangeBuf = Buffer.from(await rangeRes.arrayBuffer());
    assert.deepEqual(rangeBuf, mobileBytes.subarray(0, 8));

    // Disable splash while preserving APK artifacts
    const disRes = await fetch(`${baseUrl}/api/splash/disable`, {
      method: 'POST',
      headers: { Cookie: cookie }
    });
    assert.equal(disRes.status, 200);
    const disState = await disRes.json();
    assert.equal(disState.status, 'DISABLED');
    assert.equal(disState.manifest.version, 2);
    assert.equal(disState.manifest.enabled, false);

    assertApkArtifactsUntouched();
  });

  it('supports mobile-only publish, keeping mobile while clearing/replacing TV, and rejects invalid schedules', async () => {
    await login();
    const now = Date.now();

    const badSlugRes = await fetch(`${baseUrl}/api/splash/publish`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: '../evil',
        version: 1,
        enabled: true,
        startAtEpochMs: now,
        endAtEpochMs: now + 1000
      })
    });
    assert.equal(badSlugRes.status, 400);

    const badDatesRes = await fetch(`${baseUrl}/api/splash/publish`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'bad_dates',
        version: 1,
        enabled: true,
        startAtEpochMs: now + 5000,
        endAtEpochMs: now
      })
    });
    assert.equal(badDatesRes.status, 400);

    const mobileBytes = makeMp4Buffer('only-mobile-bytes');
    const upMobile = await (await fetch(`${baseUrl}/api/splash/upload/mobile`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
      body: mobileBytes
    })).json();

    const mobileOnlyState = await (await fetch(`${baseUrl}/api/splash/publish`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'solo_mobile',
        version: 1,
        enabled: true,
        startAtEpochMs: now - 1000,
        endAtEpochMs: now + 60_000,
        mobileAction: 'replace',
        mobileStagedFile: upMobile.stagedFile,
        tvAction: 'clear'
      })
    })).json();

    assert.equal(mobileOnlyState.manifest.mobileAssetUrl, 'https://apks.example.com/apks/splash/solo_mobile_v1_mobile.mp4');
    assert.equal(mobileOnlyState.manifest.tvAssetUrl, null);
    assert.equal(mobileOnlyState.manifest.tvSha256, null);

    // Keep mobile while adding TV
    const tvBytes = makeMp4Buffer('later-tv-bytes');
    const upTv = await (await fetch(`${baseUrl}/api/splash/upload/tv`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
      body: tvBytes
    })).json();

    const bothState = await (await fetch(`${baseUrl}/api/splash/publish`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'solo_mobile',
        version: 2,
        enabled: true,
        startAtEpochMs: now - 1000,
        endAtEpochMs: now + 60_000,
        mobileAction: 'keep',
        tvAction: 'replace',
        tvStagedFile: upTv.stagedFile
      })
    })).json();

    assert.equal(bothState.manifest.mobileAssetUrl, 'https://apks.example.com/apks/splash/solo_mobile_v1_mobile.mp4');
    assert.equal(bothState.manifest.mobileSha256, sha256Hex(mobileBytes));
    assert.equal(bothState.manifest.tvAssetUrl, 'https://apks.example.com/apks/splash/solo_mobile_v2_tv.mp4');
    assert.equal(bothState.manifest.tvSha256, sha256Hex(tvBytes));

    assertApkArtifactsUntouched();
  });

  it('keeps staged and active files untouched when tv validation fails after mobile staging, and handles suffix/malformed ranges', async () => {
    await login();
    const now = Date.now();
    const mobileBytes = makeMp4Buffer('atomic-mobile-bytes');
    const upMobile = await (await fetch(`${baseUrl}/api/splash/upload/mobile`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
      body: mobileBytes
    })).json();

    // Fail TV validation with a missing staged file
    const failedPubRes = await fetch(`${baseUrl}/api/splash/publish`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'atomic_test',
        version: 1,
        enabled: true,
        startAtEpochMs: now - 1000,
        endAtEpochMs: now + 60_000,
        mobileAction: 'replace',
        mobileStagedFile: upMobile.stagedFile,
        tvAction: 'replace',
        tvStagedFile: '.staging_tv_1234567890_deadbeef.mp4'
      })
    });
    assert.equal(failedPubRes.status, 400);

    // Staged mobile file must still exist and not be promoted to atomic_test_v1_mobile.mp4
    const splashDir = path.join(tempDir, 'splash');
    assert.ok(fs.existsSync(path.join(splashDir, upMobile.stagedFile)));
    assert.ok(!fs.existsSync(path.join(splashDir, 'atomic_test_v1_mobile.mp4')));

    // Suffix byte range on staged file
    const suffixRes = await fetch(`${baseUrl}/api/splash/media/${encodeURIComponent(upMobile.stagedFile)}`, {
      headers: { Cookie: cookie, Range: 'bytes=-8' }
    });
    assert.equal(suffixRes.status, 206);
    assert.equal(
      suffixRes.headers.get('content-range'),
      `bytes ${mobileBytes.length - 8}-${mobileBytes.length - 1}/${mobileBytes.length}`
    );
    assert.deepEqual(Buffer.from(await suffixRes.arrayBuffer()), mobileBytes.subarray(-8));

    // Empty byte range `bytes=-` should return 416
    const emptyRangeRes = await fetch(`${baseUrl}/api/splash/media/${encodeURIComponent(upMobile.stagedFile)}`, {
      headers: { Cookie: cookie, Range: 'bytes=-' }
    });
    assert.equal(emptyRangeRes.status, 416);

    // Malformed percent-encoding should return 400 instead of 500
    const badUriRes = await fetch(`${baseUrl}/api/splash/media/%ZZ`, {
      headers: { Cookie: cookie }
    });
    assert.equal(badUriRes.status, 400);
  });
});
