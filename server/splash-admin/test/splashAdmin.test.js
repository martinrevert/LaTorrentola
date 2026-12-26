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
    assert.equal(diskManifest.schemaVersion, 2);
    assert.ok(Number.isFinite(diskManifest.generatedAtEpochMs));
    assert.deepEqual(
      {
        version: diskManifest.version,
        id: diskManifest.id,
        enabled: diskManifest.enabled,
        backgroundColorHex: diskManifest.backgroundColorHex,
        startAtEpochMs: diskManifest.startAtEpochMs,
        endAtEpochMs: diskManifest.endAtEpochMs,
        mobileAssetUrl: diskManifest.mobileAssetUrl,
        mobileSha256: diskManifest.mobileSha256,
        tvAssetUrl: diskManifest.tvAssetUrl,
        tvSha256: diskManifest.tvSha256
      },
      {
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
      }
    );
    assert.equal(diskManifest.campaigns.length, 1);
    assert.equal(diskManifest.campaigns[0].id, 'halloween_2026');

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

  it('supports unlimited future non-overlapping campaigns, rejects overlaps with 409, reactivates expired campaigns, and cleans files only on delete', async () => {
    await login();
    const now = Date.now();
    const day = 86_400_000;

    async function uploadVariant(variant, label) {
      const bytes = makeMp4Buffer(label);
      const res = await fetch(`${baseUrl}/api/splash/upload/${variant}`, {
        method: 'POST',
        headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
        body: bytes
      });
      assert.equal(res.status, 200);
      return { staged: await res.json(), bytes };
    }

    // 1. Create an expired campaign (in the past) with video assets — its files MUST remain on disk for reactivation!
    const expMobile = await uploadVariant('mobile', 'expired-halloween-mobile');
    const expRes = await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'halloween_old',
        name: 'Halloween Pasado',
        version: 1,
        enabled: true,
        backgroundColorHex: '#111111',
        startAtEpochMs: now - 10 * day,
        endAtEpochMs: now - 5 * day,
        mobileAction: 'replace',
        mobileStagedFile: expMobile.staged.stagedFile,
        tvAction: 'clear'
      })
    });
    assert.equal(expRes.status, 201);
    const expState = await expRes.json();
    assert.equal(expState.campaigns.find((c) => c.id === 'halloween_old').status, 'EXPIRED');
    assert.ok(fs.existsSync(path.join(tempDir, 'splash', 'halloween_old_v1_mobile.mp4')));

    // 2. Create active campaign #1 (now - 1d .. now + 3d)
    const c1Mobile = await uploadVariant('mobile', 'fiestas-mobile');
    const c1Tv = await uploadVariant('tv', 'fiestas-tv');
    const c1Res = await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'fiestas',
        name: 'Fiestas 2026',
        version: 1,
        enabled: true,
        startAtEpochMs: now - day,
        endAtEpochMs: now + 3 * day,
        mobileAction: 'replace',
        mobileStagedFile: c1Mobile.staged.stagedFile,
        tvAction: 'replace',
        tvStagedFile: c1Tv.staged.stagedFile
      })
    });
    assert.equal(c1Res.status, 201);

    // 3. Reject overlapping future campaign with HTTP 409 Conflict (including exact boundary touch)
    const overlapRes = await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'solapada',
        name: 'Solapada',
        version: 1,
        enabled: true,
        startAtEpochMs: now + 2 * day,
        endAtEpochMs: now + 6 * day
      })
    });
    assert.equal(overlapRes.status, 409);
    const overlapBody = await overlapRes.json();
    assert.equal(overlapBody.conflict.id, 'fiestas');

    // 4. Schedule multiple non-overlapping future campaigns (#2, #3, #4) with no limit
    const c2Mobile = await uploadVariant('mobile', 'verano-mobile');
    const c2Res = await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'verano_2027',
        name: 'Verano 2027',
        version: 1,
        enabled: true,
        startAtEpochMs: now + 4 * day,
        endAtEpochMs: now + 10 * day,
        mobileAction: 'replace',
        mobileStagedFile: c2Mobile.staged.stagedFile
      })
    });
    assert.equal(c2Res.status, 201);

    const c3Res = await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'carnaval_2027',
        name: 'Carnaval 2027',
        version: 1,
        enabled: true,
        startAtEpochMs: now + 11 * day,
        endAtEpochMs: now + 15 * day
      })
    });
    assert.equal(c3Res.status, 201);

    // Verify published splash_manifest.json v2 contains active + all upcoming campaigns chronologically,
    // while legacy top-level fields reflect the active campaign ('fiestas')
    const manifest = JSON.parse(fs.readFileSync(path.join(tempDir, 'splash_manifest.json'), 'utf8'));
    assert.equal(manifest.schemaVersion, 2);
    assert.equal(manifest.id, 'fiestas');
    assert.equal(manifest.enabled, true);
    assert.deepEqual(manifest.campaigns.map((c) => c.id), ['fiestas', 'verano_2027', 'carnaval_2027']);

    // Expired campaign's MP4 MUST still exist on disk!
    assert.ok(fs.existsSync(path.join(tempDir, 'splash', 'halloween_old_v1_mobile.mp4')));

    // 5. Reactivate expired campaign with conflicting dates -> 409
    const badReactivate = await fetch(`${baseUrl}/api/splash/campaigns/halloween_old/reactivate`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        startAtEpochMs: now + 5 * day,
        endAtEpochMs: now + 8 * day
      })
    });
    assert.equal(badReactivate.status, 409);

    // 6. Reactivate expired campaign with valid future dates -> succeeds, bumps version, reuses saved MP4!
    const okReactivate = await fetch(`${baseUrl}/api/splash/campaigns/halloween_old/reactivate`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        startAtEpochMs: now + 20 * day,
        endAtEpochMs: now + 25 * day
      })
    });
    assert.equal(okReactivate.status, 200);
    const reactivatedState = await okReactivate.json();
    const reactivated = reactivatedState.campaigns.find((c) => c.id === 'halloween_old');
    assert.equal(reactivated.status, 'SCHEDULED');
    assert.equal(reactivated.version, 2);
    assert.equal(reactivated.mobileSha256, sha256Hex(expMobile.bytes));
    assert.deepEqual(
      reactivatedState.manifest.campaigns.map((c) => c.id),
      ['fiestas', 'verano_2027', 'carnaval_2027', 'halloween_old']
    );

    // 7. Pause & re-enable toggle
    const pauseRes = await fetch(`${baseUrl}/api/splash/campaigns/verano_2027/toggle`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({ enabled: false })
    });
    assert.equal(pauseRes.status, 200);
    const pausedState = await pauseRes.json();
    assert.equal(pausedState.campaigns.find((c) => c.id === 'verano_2027').status, 'DISABLED');
    assert.deepEqual(
      pausedState.manifest.campaigns.map((c) => c.id),
      ['fiestas', 'carnaval_2027', 'halloween_old']
    );
    // Paused campaign file still preserved!
    assert.ok(fs.existsSync(path.join(tempDir, 'splash', 'verano_2027_v1_mobile.mp4')));

    // 8. Delete campaign -> removes from store & manifest & deletes ONLY its MP4 file!
    const delRes = await fetch(`${baseUrl}/api/splash/campaigns/verano_2027`, {
      method: 'DELETE',
      headers: { Cookie: cookie }
    });
    assert.equal(delRes.status, 200);
    const afterDel = await delRes.json();
    assert.ok(!afterDel.campaigns.some((c) => c.id === 'verano_2027'));
    assert.ok(!fs.existsSync(path.join(tempDir, 'splash', 'verano_2027_v1_mobile.mp4')));
    assert.ok(fs.existsSync(path.join(tempDir, 'splash', 'fiestas_v1_mobile.mp4')));
    assert.ok(fs.existsSync(path.join(tempDir, 'splash', 'halloween_old_v1_mobile.mp4')));

    assertApkArtifactsUntouched();
  });

  it('auto-migrates legacy single-campaign splash_manifest.json into splash_campaigns.json without data loss', async () => {
    const now = Date.now();
    const legacyBytes = makeMp4Buffer('legacy-fiestas-v6');
    const splashDir = path.join(tempDir, 'splash');
    fs.mkdirSync(splashDir, { recursive: true });
    fs.writeFileSync(path.join(splashDir, 'Fiestas_v6_mobile.mp4'), legacyBytes);
    fs.writeFileSync(
      path.join(tempDir, 'splash_manifest.json'),
      JSON.stringify({
        version: 6,
        id: 'Fiestas',
        enabled: true,
        backgroundColorHex: '#6CE00E',
        startAtEpochMs: now - 3_600_000,
        endAtEpochMs: now + 86_400_000,
        mobileAssetUrl: 'https://apks.example.com/apks/splash/Fiestas_v6_mobile.mp4',
        mobileSha256: sha256Hex(legacyBytes),
        tvAssetUrl: null,
        tvSha256: null
      }, null, 2),
      'utf8'
    );

    await login();
    const stateRes = await fetch(`${baseUrl}/api/splash/state`, { headers: { Cookie: cookie } });
    assert.equal(stateRes.status, 200);
    const state = await stateRes.json();
    assert.equal(state.status, 'ACTIVE');
    assert.equal(state.campaigns.length, 1);
    assert.equal(state.campaigns[0].id, 'Fiestas');
    assert.equal(state.campaigns[0].version, 6);
    assert.equal(state.campaigns[0].assets.mobile.exists, true);
    assert.ok(fs.existsSync(path.join(tempDir, 'splash_campaigns.json')));

    assertApkArtifactsUntouched();
  });

  it('supports forceOverride to atomically truncate active campaigns and pause covered future campaigns while preserving videos', async () => {
    await login();
    const now = Date.now();
    const day = 86_400_000;

    const activeBytes = makeMp4Buffer('active-fiestas');
    const upActive = await (await fetch(`${baseUrl}/api/splash/upload/mobile`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
      body: activeBytes
    })).json();

    const futureBytes = makeMp4Buffer('future-promo');
    const upFuture = await (await fetch(`${baseUrl}/api/splash/upload/mobile`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
      body: futureBytes
    })).json();

    // Active campaign: now - 2d .. now + 5d
    assert.equal((await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'fiestas',
        name: 'Fiestas',
        version: 1,
        enabled: true,
        startAtEpochMs: now - 2 * day,
        endAtEpochMs: now + 5 * day,
        mobileAction: 'replace',
        mobileStagedFile: upActive.stagedFile
      })
    })).status, 201);

    // Future campaign: now + 6d .. now + 9d
    assert.equal((await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'promo_futura',
        name: 'Promo Futura',
        version: 1,
        enabled: true,
        startAtEpochMs: now + 6 * day,
        endAtEpochMs: now + 9 * day,
        mobileAction: 'replace',
        mobileStagedFile: upFuture.stagedFile
      })
    })).status, 201);

    const urgentStart = now - 60_000;
    const urgentEnd = now + 8 * day;

    // Without forceOverride -> 409 listing BOTH conflicts
    const conflictRes = await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'urgente_negocio',
        name: 'Urgente Negocio',
        version: 1,
        enabled: true,
        startAtEpochMs: urgentStart,
        endAtEpochMs: urgentEnd
      })
    });
    assert.equal(conflictRes.status, 409);
    const conflictBody = await conflictRes.json();
    assert.deepEqual(conflictBody.conflicts.map((c) => c.id), ['fiestas', 'promo_futura']);

    // With forceOverride: true -> truncates 'fiestas' right before urgentStart, pauses 'promo_futura', preserves all videos!
    const overrideRes = await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'urgente_negocio',
        name: 'Urgente Negocio',
        version: 1,
        enabled: true,
        startAtEpochMs: urgentStart,
        endAtEpochMs: urgentEnd,
        forceOverride: true
      })
    });
    assert.equal(overrideRes.status, 201);
    const overrideState = await overrideRes.json();

    assert.equal(overrideState.overriddenCampaigns.length, 2);
    const fiestasAfter = overrideState.campaigns.find((c) => c.id === 'fiestas');
    const promoAfter = overrideState.campaigns.find((c) => c.id === 'promo_futura');
    const urgentAfter = overrideState.campaigns.find((c) => c.id === 'urgente_negocio');

    assert.equal(fiestasAfter.endAtEpochMs, Math.trunc(urgentStart) - 1);
    assert.equal(fiestasAfter.status, 'EXPIRED');
    assert.equal(promoAfter.enabled, false);
    assert.equal(promoAfter.status, 'DISABLED');
    assert.equal(urgentAfter.status, 'ACTIVE');
    assert.deepEqual(overrideState.manifest.campaigns.map((c) => c.id), ['urgente_negocio']);

    // Both displaced campaigns MUST keep their MP4 files on disk for later reactivation!
    assert.ok(fs.existsSync(path.join(tempDir, 'splash', 'fiestas_v1_mobile.mp4')));
    assert.ok(fs.existsSync(path.join(tempDir, 'splash', 'promo_futura_v1_mobile.mp4')));

    // Toggle re-enable of 'promo_futura' with forceOverride: true overrides 'urgente_negocio' (truncates it before promo_futura starts)
    const toggleRes = await fetch(`${baseUrl}/api/splash/campaigns/promo_futura/toggle`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({ enabled: true, forceOverride: true })
    });
    assert.equal(toggleRes.status, 200);
    const toggleState = await toggleRes.json();
    const urgentTruncated = toggleState.campaigns.find((c) => c.id === 'urgente_negocio');
    const promoRestored = toggleState.campaigns.find((c) => c.id === 'promo_futura');
    assert.equal(urgentTruncated.endAtEpochMs, promoRestored.startAtEpochMs - 1);
    assert.equal(promoRestored.enabled, true);
    assert.deepEqual(toggleState.manifest.campaigns.map((c) => c.id), ['urgente_negocio', 'promo_futura']);

    assertApkArtifactsUntouched();
  });

  it('persists mobilePrompt and tvPrompt in splash_campaigns.json, preserves them on reactivation, and excludes them from public splash_manifest.json', async () => {
    await login();
    const now = Date.now();
    const day = 86_400_000;

    // Reject oversized prompt (> 8000 chars)
    const tooLongRes = await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'prompt_too_long',
        version: 1,
        enabled: true,
        startAtEpochMs: now - day,
        endAtEpochMs: now + day,
        mobilePrompt: 'x'.repeat(8001)
      })
    });
    assert.equal(tooLongRes.status, 400);

    // Create expired campaign with both prompts
    const mobilePrompt = 'Vertical 9:16 neon lime #6CE00E logo animation with festive snowflakes.';
    const tvPrompt = 'Widescreen 16:9 cinematic dark theater intro fading from #6CE00E.';
    const createRes = await fetch(`${baseUrl}/api/splash/campaigns`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        id: 'navidad_prompts',
        name: 'Navidad Prompts',
        version: 1,
        enabled: true,
        startAtEpochMs: now - 5 * day,
        endAtEpochMs: now - day,
        mobilePrompt: `  ${mobilePrompt}  `,
        tvPrompt
      })
    });
    assert.equal(createRes.status, 201);
    const createdState = await createRes.json();
    const created = createdState.campaigns.find((c) => c.id === 'navidad_prompts');
    assert.equal(created.mobilePrompt, mobilePrompt);
    assert.equal(created.tvPrompt, tvPrompt);

    // Reactivate with future dates without resending prompts -> prompts MUST be preserved!
    const reactRes = await fetch(`${baseUrl}/api/splash/campaigns/navidad_prompts/reactivate`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        startAtEpochMs: now - 1000,
        endAtEpochMs: now + 3 * day
      })
    });
    assert.equal(reactRes.status, 200);
    const reactState = await reactRes.json();
    const reactivated = reactState.campaigns.find((c) => c.id === 'navidad_prompts');
    assert.equal(reactivated.mobilePrompt, mobilePrompt);
    assert.equal(reactivated.tvPrompt, tvPrompt);

    // Public splash_manifest.json MUST NOT leak internal prompts
    const publicManifest = JSON.parse(fs.readFileSync(path.join(tempDir, 'splash_manifest.json'), 'utf8'));
    assert.equal(publicManifest.mobilePrompt, undefined);
    assert.equal(publicManifest.tvPrompt, undefined);
    assert.equal(publicManifest.campaigns[0].mobilePrompt, undefined);
    assert.equal(publicManifest.campaigns[0].tvPrompt, undefined);

    assertApkArtifactsUntouched();
  });

  async function uploadMobile(label) {
    const res = await fetch(`${baseUrl}/api/splash/upload/mobile`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/octet-stream' },
      body: makeMp4Buffer(label)
    });
    assert.equal(res.status, 200);
    return res.json();
  }

  async function postJson(url, body) {
    return fetch(`${baseUrl}${url}`, {
      method: 'POST',
      headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });
  }

  it('pauses instead of dropping a campaign starting 1 ms before a forced override', async () => {
    await login();
    const day = 86_400_000;
    const overrideStart = Date.now() + day;
    const staged = await uploadMobile('edge-video');
    const edgeRes = await postJson('/api/splash/campaigns', {
      id: 'edge',
      version: 1,
      enabled: true,
      startAtEpochMs: overrideStart - 1,
      endAtEpochMs: overrideStart + day,
      mobileAction: 'replace',
      mobileStagedFile: staged.stagedFile
    });
    assert.equal(edgeRes.status, 201);

    const overrideRes = await postJson('/api/splash/campaigns', {
      id: 'newer',
      version: 1,
      enabled: true,
      startAtEpochMs: overrideStart,
      endAtEpochMs: overrideStart + 2 * day,
      forceOverride: true
    });
    assert.equal(overrideRes.status, 201);
    const state = await overrideRes.json();
    const edge = state.campaigns.find((c) => c.id === 'edge');
    assert.ok(edge);
    assert.equal(edge.enabled, false);
    assert.equal(edge.status, 'DISABLED');
    assert.ok(fs.existsSync(path.join(tempDir, 'splash', 'edge_v1_mobile.mp4')));

    const again = await (await fetch(`${baseUrl}/api/splash/state`, { headers: { Cookie: cookie } })).json();
    assert.ok(again.campaigns.some((c) => c.id === 'edge'));
    assert.ok(fs.existsSync(path.join(tempDir, 'splash', 'edge_v1_mobile.mp4')));
  });

  it('reactivate honors explicit enabled:false and defaults to enabled when omitted', async () => {
    await login();
    const now = Date.now();
    const day = 86_400_000;
    assert.equal((await postJson('/api/splash/campaigns', {
      id: 'live', version: 1, enabled: true, startAtEpochMs: now - day, endAtEpochMs: now + 5 * day
    })).status, 201);
    assert.equal((await postJson('/api/splash/campaigns', {
      id: 'old', version: 1, enabled: true, startAtEpochMs: now - 10 * day, endAtEpochMs: now - 5 * day
    })).status, 201);

    const pausedRes = await postJson('/api/splash/campaigns/old/reactivate', {
      enabled: false, startAtEpochMs: now + day, endAtEpochMs: now + 2 * day
    });
    assert.equal(pausedRes.status, 200);
    const paused = (await pausedRes.json()).campaigns.find((c) => c.id === 'old');
    assert.equal(paused.status, 'DISABLED');

    const conflictRes = await postJson('/api/splash/campaigns/old/reactivate', {
      startAtEpochMs: now + day, endAtEpochMs: now + 2 * day
    });
    assert.equal(conflictRes.status, 409);
  });

  it('serializes concurrent overlapping creates: one 201, one 409, no orphaned promoted files', async () => {
    await login();
    const now = Date.now();
    const day = 86_400_000;
    const [s1, s2] = await Promise.all([uploadMobile('concurrent-a'), uploadMobile('concurrent-b')]);
    const body = (id, staged) => ({
      id,
      version: 1,
      enabled: true,
      startAtEpochMs: now + day,
      endAtEpochMs: now + 3 * day,
      mobileAction: 'replace',
      mobileStagedFile: staged.stagedFile
    });
    const results = await Promise.all([
      postJson('/api/splash/campaigns', body('conc_a', s1)),
      postJson('/api/splash/campaigns', body('conc_b', s2))
    ]);
    assert.deepEqual(results.map((r) => r.status).sort(), [201, 409]);

    const state = await (await fetch(`${baseUrl}/api/splash/state`, { headers: { Cookie: cookie } })).json();
    assert.equal(state.campaigns.length, 1);
    const promoted = fs.readdirSync(path.join(tempDir, 'splash')).filter((f) => !f.startsWith('.staging_'));
    assert.equal(promoted.length, 1);
    assert.ok(!fs.readdirSync(tempDir).some((f) => f.endsWith('.tmp')));
    assertApkArtifactsUntouched();
  });
});
