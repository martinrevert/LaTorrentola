(() => {
  const DEFAULT_BG = '#6CE00E';
  const SLUG_REGEX = /^[A-Za-z0-9_-]{1,64}$/;
  const HEX_COLOR_REGEX = /^#([A-Fa-f0-9]{6}|[A-Fa-f0-9]{8})$/;

  const STATUS_META = {
    ACTIVE: { label: 'ACTIVO', cls: 'pill-active' },
    SCHEDULED: { label: 'PROGRAMADO', cls: 'pill-scheduled' },
    EXPIRED: { label: 'EXPIRADO', cls: 'pill-expired' },
    DISABLED: { label: 'DESACTIVADO', cls: 'pill-disabled' },
    UNCONFIGURED: { label: 'SIN CONFIGURAR', cls: 'pill-neutral' }
  };

  const state = {
    serverState: null,
    mobile: { action: 'keep', staged: null },
    tv: { action: 'keep', staged: null }
  };

  const $ = (id) => document.getElementById(id);

  function showToast(message, type = 'ok') {
    const el = $('toast');
    el.textContent = message;
    el.className = `toast ${type}`;
    clearTimeout(showToast._timer);
    showToast._timer = setTimeout(() => el.classList.add('hidden'), 3800);
  }

  function formatBytes(bytes) {
    if (!Number.isFinite(bytes)) return '—';
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
  }

  function toLocalDateTimeValue(epochMs) {
    const date = new Date(epochMs);
    const pad = (n) => String(n).padStart(2, '0');
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
  }

  function parseLocalDateTimeMs(value) {
    if (!value) return NaN;
    return new Date(value).getTime();
  }

  function escapeHtml(str) {
    return String(str ?? '')
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;');
  }

  async function apiFetch(url, options = {}) {
    const res = await fetch(url, {
      credentials: 'same-origin',
      headers: {
        ...(options.body && typeof options.body === 'string' ? { 'Content-Type': 'application/json' } : {}),
        ...(options.headers || {})
      },
      ...options
    });
    const data = await res.json().catch(() => ({}));
    if (res.status === 401) {
      if (!url.includes('/api/auth/login') && !url.includes('/api/auth/me')) {
        showLoginView();
      }
      throw new Error(data.error || 'Sesión expirada.');
    }
    if (!res.ok) {
      throw new Error(data.error || `Error HTTP ${res.status}`);
    }
    return data;
  }

  function showLoginView() {
    $('dashboardView').classList.add('hidden');
    $('loginView').classList.remove('hidden');
  }

  function showDashboardView() {
    $('loginView').classList.add('hidden');
    $('dashboardView').classList.remove('hidden');
  }

  function applyStageColors() {
    const raw = $('inputBgHex').value.trim();
    const valid = HEX_COLOR_REGEX.test(raw);
    const color = valid ? raw.toUpperCase() : DEFAULT_BG;
    $('stageMobile').style.background = color;
    $('stageTv').style.background = color;
    if (valid && raw.length === 7) {
      $('inputBgPicker').value = color;
    }
    const hint = $('bgHint');
    if (raw && !valid) {
      hint.textContent = 'Formato inválido. Usá #RRGGBB o #AARRGGBB.';
      hint.classList.add('error');
    } else {
      hint.innerHTML = 'Aplica al área fuera del video con <code>ContentScale.Fit</code> en móvil y TV.';
      hint.classList.remove('error');
    }
    updateJsonPreview();
  }

  function renderEpochHints() {
    const startMs = parseLocalDateTimeMs($('inputStart').value);
    const endMs = parseLocalDateTimeMs($('inputEnd').value);
    $('startEpochText').textContent = Number.isFinite(startMs) ? `${startMs} ms (${new Date(startMs).toISOString()})` : '—';
    $('endEpochText').textContent = Number.isFinite(endMs) ? `${endMs} ms (${new Date(endMs).toISOString()})` : '—';
    updateJsonPreview();
  }

  function buildCandidateManifest() {
    const m = state.serverState?.manifest;
    const baseUrl = state.serverState?.publicBaseUrl || '';
    const id = $('inputId').value.trim() || 'campana';
    const version = Number.parseInt($('inputVersion').value, 10) || 1;
    const enabled = $('inputEnabled').checked;
    const rawBg = $('inputBgHex').value.trim();
    const backgroundColorHex = HEX_COLOR_REGEX.test(rawBg) ? rawBg.toUpperCase() : DEFAULT_BG;
    const startAtEpochMs = parseLocalDateTimeMs($('inputStart').value) || 0;
    const endAtEpochMs = parseLocalDateTimeMs($('inputEnd').value) || 0;

    const variantPreview = (variant) => {
      const slot = state[variant];
      if (slot.action === 'clear') return { url: null, sha: null };
      if (slot.action === 'replace' && slot.staged) {
        return {
          url: `${baseUrl}/splash/${id}_v${version}_${variant}.mp4`,
          sha: slot.staged.sha256
        };
      }
      return {
        url: variant === 'tv' ? (m?.tvAssetUrl ?? null) : (m?.mobileAssetUrl ?? null),
        sha: variant === 'tv' ? (m?.tvSha256 ?? null) : (m?.mobileSha256 ?? null)
      };
    };

    const mobile = variantPreview('mobile');
    const tv = variantPreview('tv');
    return {
      version,
      id,
      enabled,
      backgroundColorHex,
      startAtEpochMs,
      endAtEpochMs,
      mobileAssetUrl: mobile.url,
      mobileSha256: mobile.sha,
      tvAssetUrl: tv.url,
      tvSha256: tv.sha
    };
  }

  function updateJsonPreview() {
    $('jsonPreview').textContent = JSON.stringify(buildCandidateManifest(), null, 2);
  }

  function renderVariantCard(variant) {
    const cap = variant === 'tv' ? 'Tv' : 'Mobile';
    const slot = state[variant];
    const active = state.serverState?.assets?.[variant] ?? null;
    const chip = $(`${variant}StateChip`);
    const metaEl = $(`meta${cap}`);
    const clearBtn = $(`clear${cap}Btn`);
    const videoEl = $(`previewVideo${cap}`);
    const emptyEl = $(`empty${cap}`);

    let info = null;
    if (slot.action === 'replace' && slot.staged) {
      info = {
        label: 'Listo para publicar',
        chipCls: 'chip-staged',
        filename: slot.staged.stagedFile,
        sizeBytes: slot.staged.sizeBytes,
        sha256: slot.staged.sha256,
        probe: slot.staged.probe,
        previewUrl: slot.staged.previewUrl
      };
    } else if (slot.action === 'keep' && active) {
      info = {
        label: active.exists ? 'Activo' : 'Falta en disco',
        chipCls: active.exists ? 'chip-ok' : 'chip-warn',
        filename: active.filename || active.url,
        sizeBytes: active.sizeBytes,
        sha256: active.sha256,
        probe: active.probe,
        previewUrl: active.previewUrl
      };
    } else if (slot.action === 'clear') {
      info = null;
    }

    if (!info) {
      chip.textContent = slot.action === 'clear' ? 'Se quitará' : 'Sin video';
      chip.className = `chip ${slot.action === 'clear' ? 'chip-warn' : 'chip-muted'}`;
      metaEl.classList.add('hidden');
      metaEl.innerHTML = '';
      clearBtn.classList.add('hidden');
      videoEl.removeAttribute('src');
      videoEl.load();
      videoEl.classList.add('hidden');
      emptyEl.classList.remove('hidden');
      return;
    }

    chip.textContent = info.label;
    chip.className = `chip ${info.chipCls}`;
    clearBtn.classList.remove('hidden');

    const badges = [];
    if (info.sizeBytes) badges.push(formatBytes(info.sizeBytes));
    if (info.probe) {
      if (info.probe.width && info.probe.height) badges.push(`${info.probe.width}×${info.probe.height}`);
      if (info.probe.durationSec != null) badges.push(`${info.probe.durationSec}s`);
      if (info.probe.videoCodec) badges.push(info.probe.videoCodec);
      if (info.probe.pixFmt) badges.push(info.probe.pixFmt);
      if (info.probe.fps) badges.push(`${info.probe.fps} fps`);
      badges.push(info.probe.audioCodec ? `audio: ${info.probe.audioCodec}` : 'sin audio');
    }

    const warnings = info.probe?.warnings || [];
    metaEl.innerHTML = `
      <div class="mono small"><strong>${escapeHtml(info.filename)}</strong></div>
      <div class="meta-badges">${badges.map((b) => `<span class="meta-badge">${escapeHtml(b)}</span>`).join('')}</div>
      <div class="sha-line">
        <span class="mono">SHA-256: ${escapeHtml(info.sha256)}</span>
        <button type="button" class="btn btn-chip" data-copy="${escapeHtml(info.sha256)}">Copiar</button>
      </div>
      ${warnings.length ? `<ul class="warning-list">${warnings.map((w) => `<li>${escapeHtml(w)}</li>`).join('')}</ul>` : ''}
    `;
    metaEl.classList.remove('hidden');

    if (info.previewUrl) {
      if (videoEl.getAttribute('src') !== info.previewUrl) {
        videoEl.setAttribute('src', info.previewUrl);
        videoEl.load();
      }
      videoEl.classList.remove('hidden');
      emptyEl.classList.add('hidden');
    } else {
      videoEl.classList.add('hidden');
      emptyEl.classList.remove('hidden');
    }
  }

  function hydrateFromState(data) {
    state.serverState = data;
    state.mobile = { action: 'keep', staged: null };
    state.tv = { action: 'keep', staged: null };

    const meta = STATUS_META[data.status] || STATUS_META.UNCONFIGURED;
    const badge = $('statusBadge');
    badge.textContent = meta.label;
    badge.className = `pill ${meta.cls}`;

    const apk = data.apkHealth || {};
    const apkBadge = $('apkHealthBadge');
    if (apk.exists) {
      apkBadge.innerHTML = `<span class="dot-ok"></span><span>APK Updates intactos · vCode ${escapeHtml(apk.versionCode)}</span>`;
    } else {
      apkBadge.innerHTML = `<span class="dot-ok"></span><span>APK Updates: sin manifest.json</span>`;
    }

    const link = $('manifestLink');
    if (data.manifestUrl && data.manifest) {
      link.href = data.manifestUrl;
      link.classList.remove('hidden');
    } else {
      link.classList.add('hidden');
    }

    const m = data.manifest;
    const now = data.serverTimeMs || Date.now();
    const autoInc = $('inputAutoIncrement').checked;
    if (m) {
      $('inputId').value = m.id || '';
      const baseVer = Number.isInteger(m.version) && m.version >= 1 ? m.version : 1;
      $('inputVersion').value = autoInc ? baseVer + 1 : baseVer;
      $('inputEnabled').checked = Boolean(m.enabled);
      $('inputBgHex').value = m.backgroundColorHex || DEFAULT_BG;
      $('inputStart').value = toLocalDateTimeValue(m.startAtEpochMs || now);
      $('inputEnd').value = toLocalDateTimeValue(m.endAtEpochMs || (now + 7 * 86_400_000));
    } else {
      $('inputId').value = 'especial_2026';
      $('inputVersion').value = '1';
      $('inputEnabled').checked = true;
      $('inputBgHex').value = DEFAULT_BG;
      $('inputStart').value = toLocalDateTimeValue(now);
      $('inputEnd').value = toLocalDateTimeValue(now + 7 * 86_400_000);
    }

    applyStageColors();
    renderEpochHints();
    renderVariantCard('mobile');
    renderVariantCard('tv');
    updateJsonPreview();
  }

  async function loadState() {
    const data = await apiFetch('/api/splash/state');
    hydrateFromState(data);
  }

  function uploadFile(variant, file) {
    if (!file) return;
    const maxBytes = state.serverState?.maxUploadBytes || 15 * 1024 * 1024;
    if (file.size > maxBytes) {
      showToast(`El archivo supera el límite de ${(maxBytes / (1024 * 1024)).toFixed(0)} MB.`, 'err');
      return;
    }

    const cap = variant === 'tv' ? 'Tv' : 'Mobile';
    const wrap = $(`progressWrap${cap}`);
    const bar = $(`progressBar${cap}`);
    const text = $(`progressText${cap}`);
    wrap.classList.remove('hidden');
    bar.style.width = '0%';
    text.textContent = '0%';

    const xhr = new XMLHttpRequest();
    xhr.open('POST', `/api/splash/upload/${variant}`, true);
    xhr.withCredentials = true;
    xhr.setRequestHeader('Content-Type', 'application/octet-stream');

    xhr.upload.onprogress = (ev) => {
      if (ev.lengthComputable) {
        const pct = Math.round((ev.loaded / ev.total) * 100);
        bar.style.width = `${pct}%`;
        text.textContent = `${pct}%`;
      }
    };

    xhr.onload = () => {
      wrap.classList.add('hidden');
      let payload = {};
      try {
        payload = JSON.parse(xhr.responseText || '{}');
      } catch {
        payload = {};
      }
      if (xhr.status === 401) {
        showLoginView();
        showToast('Sesión expirada.', 'err');
        return;
      }
      if (xhr.status < 200 || xhr.status >= 300) {
        showToast(payload.error || `Error subiendo MP4 (${xhr.status})`, 'err');
        return;
      }
      state[variant] = { action: 'replace', staged: payload };
      renderVariantCard(variant);
      updateJsonPreview();
      showToast(`MP4 ${variant === 'tv' ? 'TV' : 'móvil'} listo y verificado.`, 'ok');
    };

    xhr.onerror = () => {
      wrap.classList.add('hidden');
      showToast('Error de red durante la subida.', 'err');
    };

    xhr.send(file);
  }

  function bindDropzone(variant) {
    const cap = variant === 'tv' ? 'Tv' : 'Mobile';
    const drop = $(`drop${cap}`);
    const input = $(`file${cap}`);

    drop.addEventListener('click', () => input.click());
    drop.addEventListener('keydown', (ev) => {
      if (ev.key === 'Enter' || ev.key === ' ') {
        ev.preventDefault();
        input.click();
      }
    });
    input.addEventListener('change', () => {
      const file = input.files?.[0];
      if (file) uploadFile(variant, file);
      input.value = '';
    });
    drop.addEventListener('dragover', (ev) => {
      ev.preventDefault();
      drop.classList.add('dragover');
    });
    drop.addEventListener('dragleave', () => drop.classList.remove('dragover'));
    drop.addEventListener('drop', (ev) => {
      ev.preventDefault();
      drop.classList.remove('dragover');
      const file = ev.dataTransfer?.files?.[0];
      if (file) uploadFile(variant, file);
    });
    $(`clear${cap}Btn`).addEventListener('click', () => {
      state[variant] = { action: 'clear', staged: null };
      renderVariantCard(variant);
      updateJsonPreview();
    });
  }

  // EVENT WIRING
  $('loginForm').addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const errEl = $('loginError');
    errEl.classList.add('hidden');
    $('loginSubmit').disabled = true;
    try {
      await apiFetch('/api/auth/login', {
        method: 'POST',
        body: JSON.stringify({
          username: $('loginUser').value.trim(),
          password: $('loginPass').value
        })
      });
      $('loginPass').value = '';
      showDashboardView();
      await loadState();
    } catch (err) {
      errEl.textContent = err.message;
      errEl.classList.remove('hidden');
    } finally {
      $('loginSubmit').disabled = false;
    }
  });

  $('logoutBtn').addEventListener('click', async () => {
    try {
      await apiFetch('/api/auth/logout', { method: 'POST' });
    } catch {
      // ignore
    }
    showLoginView();
  });

  $('refreshBtn').addEventListener('click', () => {
    loadState().then(() => showToast('Estado actualizado.', 'ok')).catch((e) => showToast(e.message, 'err'));
  });

  $('disableBtn').addEventListener('click', async () => {
    try {
      const updated = await apiFetch('/api/splash/disable', { method: 'POST' });
      hydrateFromState(updated);
      showToast('Splash especial desactivado (clientes usan default).', 'ok');
    } catch (err) {
      showToast(err.message, 'err');
    }
  });

  $('inputId').addEventListener('input', () => {
    const val = $('inputId').value.trim();
    const hint = $('idHint');
    if (val && !SLUG_REGEX.test(val)) {
      hint.textContent = 'Slug inválido: solo letras, números, "-" o "_".';
      hint.classList.add('error');
    } else {
      hint.textContent = 'Solo letras, números, "-" o "_".';
      hint.classList.remove('error');
    }
    updateJsonPreview();
  });

  $('inputVersion').addEventListener('input', updateJsonPreview);
  $('inputEnabled').addEventListener('change', updateJsonPreview);
  $('inputStart').addEventListener('change', renderEpochHints);
  $('inputEnd').addEventListener('change', renderEpochHints);

  $('inputBgPicker').addEventListener('input', () => {
    $('inputBgHex').value = $('inputBgPicker').value.toUpperCase();
    applyStageColors();
  });
  $('inputBgHex').addEventListener('input', applyStageColors);
  $('btnDefaultBg').addEventListener('click', () => {
    $('inputBgHex').value = DEFAULT_BG;
    $('inputBgPicker').value = DEFAULT_BG;
    applyStageColors();
  });

  document.querySelectorAll('[data-preset]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const days = Number(btn.getAttribute('data-preset'));
      const now = Date.now();
      $('inputStart').value = toLocalDateTimeValue(now);
      $('inputEnd').value = toLocalDateTimeValue(now + days * 86_400_000);
      renderEpochHints();
    });
  });

  document.querySelectorAll('[data-replay]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const vid = $(btn.getAttribute('data-replay'));
      if (!vid || !vid.getAttribute('src')) return;
      vid.currentTime = 0;
      vid.play().catch(() => {});
    });
  });

  document.querySelectorAll('[data-mute]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const vid = $(btn.getAttribute('data-mute'));
      if (!vid) return;
      vid.muted = !vid.muted;
      btn.textContent = vid.muted ? 'Sonido: OFF' : 'Sonido: ON';
    });
  });

  $('copyJsonBtn').addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText($('jsonPreview').textContent);
      showToast('JSON copiado al portapapeles.', 'ok');
    } catch {
      showToast('No se pudo copiar el JSON.', 'err');
    }
  });

  document.addEventListener('click', async (ev) => {
    const target = ev.target.closest('[data-copy]');
    if (!target) return;
    try {
      await navigator.clipboard.writeText(target.getAttribute('data-copy'));
      showToast('SHA-256 copiado.', 'ok');
    } catch {
      showToast('No se pudo copiar el hash.', 'err');
    }
  });

  $('publishForm').addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const errEl = $('formError');
    errEl.classList.add('hidden');

    const candidate = buildCandidateManifest();
    if (!SLUG_REGEX.test(candidate.id)) {
      errEl.textContent = 'El ID debe contener solo letras, números, "-" o "_".';
      errEl.classList.remove('hidden');
      return;
    }
    if (!Number.isFinite(candidate.startAtEpochMs) || !Number.isFinite(candidate.endAtEpochMs) || candidate.endAtEpochMs <= candidate.startAtEpochMs) {
      errEl.textContent = 'La fecha de fin debe ser posterior a la fecha de inicio.';
      errEl.classList.remove('hidden');
      return;
    }

    const btn = $('publishBtn');
    btn.disabled = true;
    try {
      const updated = await apiFetch('/api/splash/publish', {
        method: 'POST',
        body: JSON.stringify({
          id: candidate.id,
          version: candidate.version,
          enabled: candidate.enabled,
          backgroundColorHex: $('inputBgHex').value.trim(),
          startAtEpochMs: candidate.startAtEpochMs,
          endAtEpochMs: candidate.endAtEpochMs,
          mobileAction: state.mobile.action,
          mobileStagedFile: state.mobile.staged?.stagedFile ?? null,
          tvAction: state.tv.action,
          tvStagedFile: state.tv.staged?.stagedFile ?? null
        })
      });
      hydrateFromState(updated);
      showToast('splash_manifest.json publicado correctamente.', 'ok');
    } catch (err) {
      errEl.textContent = err.message;
      errEl.classList.remove('hidden');
    } finally {
      btn.disabled = false;
    }
  });

  bindDropzone('mobile');
  bindDropzone('tv');

  (async () => {
    try {
      await apiFetch('/api/auth/me');
      showDashboardView();
      await loadState();
    } catch {
      showLoginView();
    }
  })();
})();
