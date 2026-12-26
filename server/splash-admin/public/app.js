(() => {
  const DEFAULT_BG = '#6CE00E';
  const SLUG_REGEX = /^[A-Za-z0-9_-]{1,64}$/;
  const HEX_COLOR_REGEX = /^#([A-Fa-f0-9]{6}|[A-Fa-f0-9]{8})$/;

  const STATUS_META = {
    ACTIVE: { label: 'ACTIVA', cls: 'pill-active' },
    SCHEDULED: { label: 'PROGRAMADA', cls: 'pill-scheduled' },
    EXPIRED: { label: 'VENCIDA', cls: 'pill-expired' },
    DISABLED: { label: 'PAUSADA', cls: 'pill-disabled' },
    UNCONFIGURED: { label: 'SOLO DEFAULT', cls: 'pill-neutral' }
  };

  const state = {
    serverState: null,
    filter: 'ALL',
    editorMode: 'create', // 'create' | 'edit' | 'reactivate'
    editingId: null,
    mobile: { action: 'clear', staged: null },
    tv: { action: 'clear', staged: null }
  };

  const $ = (id) => document.getElementById(id);

  function showToast(message, type = 'ok') {
    const el = $('toast');
    el.textContent = message;
    el.className = `toast ${type}`;
    clearTimeout(showToast._timer);
    showToast._timer = setTimeout(() => el.classList.add('hidden'), 4200);
  }

  async function copyTextToClipboard(text) {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text);
      return;
    }
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.setAttribute('readonly', '');
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.select();
    const ok = document.execCommand('copy');
    document.body.removeChild(ta);
    if (!ok) {
      throw new Error('Copy fallback failed');
    }
  }

  function updatePromptUi(variant) {
    const cap = variant === 'tv' ? 'Tv' : 'Mobile';
    const input = $(`input${cap}Prompt`);
    const chip = $(`${variant}PromptChip`);
    const count = $(`${variant}PromptCount`);
    const summaryCopyBtn = $(`copy${cap}PromptSummaryBtn`);
    const bodyCopyBtn = $(`copy${cap}PromptBtn`);
    if (!input) return;
    const len = input.value.length;
    const hasText = input.value.trim().length > 0;
    if (count) count.textContent = `${len} / 8000`;
    if (chip) {
      chip.textContent = hasText ? 'Guardado' : 'Opcional';
      chip.className = hasText ? 'chip chip-ok' : 'chip chip-muted';
    }
    if (summaryCopyBtn) summaryCopyBtn.classList.toggle('hidden', !hasText);
    if (bodyCopyBtn) bodyCopyBtn.disabled = !hasText;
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

  function parseLocalDateTimeMs(value, { isEnd = false } = {}) {
    if (!value) return NaN;
    const d = new Date(value);
    const ms = d.getTime();
    if (!Number.isFinite(ms)) return NaN;
    // Normalize :59 minute endpoints to end of that minute (23:59:59.999) so full-day ranges cover the final minute.
    if (isEnd && d.getMinutes() === 59 && d.getSeconds() === 0 && d.getMilliseconds() === 0) {
      return ms + 59_999;
    }
    return ms;
  }

  function formatLocalDateTime(epochMs) {
    if (!Number.isFinite(epochMs)) return '—';
    return new Date(epochMs).toLocaleString('es-AR', {
      day: '2-digit',
      month: '2-digit',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit'
    });
  }

  function formatDurationLabel(startMs, endMs) {
    const diffMs = Math.max(0, endMs - startMs);
    const days = Math.round(diffMs / 86_400_000);
    if (days >= 1) return `${days} día${days === 1 ? '' : 's'}`;
    const hours = Math.max(1, Math.round(diffMs / 3_600_000));
    return `${hours} h`;
  }

  function endOfDayLocal(date) {
    const d = new Date(date.getTime());
    d.setHours(23, 59, 0, 0);
    return d.getTime();
  }

  function escapeHtml(str) {
    return String(str ?? '')
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;');
  }

  function slugify(text) {
    return String(text || '')
      .normalize('NFD')
      .replace(/[\u0300-\u036f]/g, '')
      .replace(/[^A-Za-z0-9_-]+/g, '_')
      .replace(/^_+|_+$/g, '')
      .slice(0, 64);
  }

  function getCampaigns() {
    return Array.isArray(state.serverState?.campaigns) ? state.serverState.campaigns : [];
  }

  function getEditingCampaign() {
    if (!state.editingId) return null;
    return getCampaigns().find((c) => c.id === state.editingId) || null;
  }

  function findClientOverlaps(startMs, endMs, enabled, { excludeId = undefined } = {}) {
    if (!enabled || !Number.isFinite(startMs) || !Number.isFinite(endMs) || endMs <= startMs) {
      return [];
    }
    const resolvedExclude = excludeId !== undefined
      ? excludeId
      : (state.editorMode === 'create' ? null : state.editingId);
    const conflicts = [];
    for (const c of getCampaigns()) {
      if (!c.enabled) continue;
      if (resolvedExclude && c.id === resolvedExclude) continue;
      if (startMs <= c.endAtEpochMs && c.startAtEpochMs <= endMs) {
        conflicts.push(c);
      }
    }
    return conflicts.sort((a, b) => a.startAtEpochMs - b.startAtEpochMs);
  }

  function computeNextFreeWindow(durationDays = 7) {
    const now = state.serverState?.serverTimeMs || Date.now();
    const startMinute = new Date(now);
    startMinute.setSeconds(0, 0);
    let candidateStart = startMinute.getTime();
    const excludeId = state.editorMode === 'create' ? null : state.editingId;
    const enabledUpcoming = getCampaigns()
      .filter((c) => c.enabled && (!excludeId || c.id !== excludeId) && c.endAtEpochMs >= candidateStart)
      .sort((a, b) => a.startAtEpochMs - b.startAtEpochMs);

    const computeCandidateEnd = (startMs) => {
      const rawEnd = endOfDayLocal(new Date(startMs + (durationDays - 1) * 86_400_000));
      return Math.max(rawEnd, startMs + 3_600_000);
    };

    for (const c of enabledUpcoming) {
      const candidateEnd = computeCandidateEnd(candidateStart) + 59_999;
      if (candidateEnd < c.startAtEpochMs) {
        break;
      }
      // Move start to the next day at 00:00 after conflicting campaign ends (or +1 minute if mid-day)
      const afterEnd = new Date(c.endAtEpochMs + 1000);
      afterEnd.setSeconds(0, 0);
      if (afterEnd.getTime() <= c.endAtEpochMs) {
        afterEnd.setMinutes(afterEnd.getMinutes() + 1);
      }
      candidateStart = Math.max(candidateStart, afterEnd.getTime());
    }

    return {
      startMs: candidateStart,
      endMs: computeCandidateEnd(candidateStart)
    };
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
      const err = new Error(data.error || `Error HTTP ${res.status}`);
      err.status = res.status;
      err.data = data;
      throw err;
    }
    return data;
  }

  function formatDateAndTimeParts(epochMs) {
    const d = new Date(epochMs);
    const dateStr = d.toLocaleDateString('es-AR', { day: '2-digit', month: '2-digit', year: 'numeric' });
    const timeStr = d.toLocaleTimeString('es-AR', { hour: '2-digit', minute: '2-digit', hour12: false });
    return { dateStr, timeStr };
  }

  function openOverrideDialog({ conflicts, targetStartMs, targetLabel, onConfirm }) {
    const modal = $('overrideModal');
    const titleEl = $('overrideModalTitle');
    const msgEl = $('overrideModalMessage');
    const listEl = $('overrideConflictList');
    const confirmBtn = $('overrideConfirmBtn');
    const cancelBtn = $('overrideCancelBtn');
    const closeBtn = $('overrideModalClose');

    const single = conflicts.length === 1 ? conflicts[0] : null;
    if (single) {
      const cName = single.name || single.id;
      const endParts = formatDateAndTimeParts(single.endAtEpochMs);
      const isCurrentlyActive = single.status === 'ACTIVE';
      titleEl.textContent = isCurrentlyActive ? 'Reemplazar campaña vigente' : 'Reemplazar campaña programada';
      msgEl.innerHTML = isCurrentlyActive
        ? `La campaña <strong>«${escapeHtml(cName)}»</strong> está vigente hasta el <strong>${escapeHtml(endParts.dateStr)} a las ${escapeHtml(endParts.timeStr)}</strong>, pero si querés reemplazarla por <strong>«${escapeHtml(targetLabel)}»</strong> dale <strong>Aceptar y reemplazar</strong> a este diálogo.`
        : `La campaña <strong>«${escapeHtml(cName)}»</strong> está programada hasta el <strong>${escapeHtml(endParts.dateStr)} a las ${escapeHtml(endParts.timeStr)}</strong>, pero si querés reemplazarla por <strong>«${escapeHtml(targetLabel)}»</strong> dale <strong>Aceptar y reemplazar</strong> a este diálogo.`;
    } else {
      titleEl.textContent = `Reemplazar ${conflicts.length} campañas en conflicto`;
      msgEl.innerHTML = `Las fechas elegidas para <strong>«${escapeHtml(targetLabel)}»</strong> se superponen con <strong>${conflicts.length} campañas</strong>. Si querés reemplazarlas, dale <strong>Aceptar y reemplazar</strong> a este diálogo.`;
    }

    listEl.innerHTML = conflicts.map((c) => {
      const cName = c.name && c.name !== c.id ? `${c.name} (${c.id})` : c.id;
      const willTruncate = Number.isFinite(targetStartMs) && c.startAtEpochMs < targetStartMs - 1;
      const actionDesc = willTruncate
        ? `Se acortará su vigencia hasta justo antes del inicio (${formatLocalDateTime(targetStartMs - 1)}).`
        : 'Pasará a estado Pausada (sin perder sus videos ni fechas).';
      return `
        <div class="modal-conflict-item">
          <div><strong>${escapeHtml(cName)}</strong></div>
          <div class="muted">${escapeHtml(formatLocalDateTime(c.startAtEpochMs))} → ${escapeHtml(formatLocalDateTime(c.endAtEpochMs))}</div>
          <div>${escapeHtml(actionDesc)}</div>
        </div>
      `;
    }).join('');

    const close = () => {
      modal.classList.add('hidden');
      confirmBtn.onclick = null;
      cancelBtn.onclick = null;
      closeBtn.onclick = null;
      modal.onclick = null;
      document.removeEventListener('keydown', onKeyDown);
    };
    const onKeyDown = (ev) => {
      if (ev.key === 'Escape') close();
    };
    document.addEventListener('keydown', onKeyDown);

    cancelBtn.onclick = close;
    closeBtn.onclick = close;
    modal.onclick = (ev) => {
      if (ev.target === modal) close();
    };
    confirmBtn.onclick = async () => {
      confirmBtn.disabled = true;
      try {
        await onConfirm();
        close();
      } finally {
        confirmBtn.disabled = false;
      }
    };

    modal.classList.remove('hidden');
    confirmBtn.focus();
  }

  function showLoginView() {
    $('dashboardView').classList.add('hidden');
    $('loginView').classList.remove('hidden');
  }

  function showDashboardView() {
    $('loginView').classList.add('hidden');
    $('dashboardView').classList.remove('hidden');
  }

  function androidHexToCssColor(hex) {
    const normalized = HEX_COLOR_REGEX.test(hex || '') ? hex.toUpperCase() : DEFAULT_BG;
    if (normalized.length === 9) {
      return `#${normalized.slice(3, 9)}${normalized.slice(1, 3)}`;
    }
    return normalized;
  }

  function applyStageColors() {
    const raw = $('inputBgHex').value.trim();
    const valid = HEX_COLOR_REGEX.test(raw);
    const cssColor = androidHexToCssColor(raw);
    $('stageMobile').style.background = cssColor;
    $('stageTv').style.background = cssColor;
    if (valid) {
      $('inputBgPicker').value = raw.length === 9 ? `#${raw.slice(3, 9).toUpperCase()}` : raw.toUpperCase();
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

  function defaultSaveButtonLabel() {
    if (state.editorMode === 'reactivate') return 'Reactivar y publicar campaña';
    if (state.editorMode === 'edit') return 'Guardar cambios';
    return 'Crear y publicar campaña';
  }

  function updateOverlapBanner() {
    const banner = $('overlapStatusBanner');
    const saveBtn = $('saveCampaignBtn');
    const startMs = parseLocalDateTimeMs($('inputStart').value, { isEnd: false });
    const endMs = parseLocalDateTimeMs($('inputEnd').value, { isEnd: true });
    const enabled = $('inputEnabled').checked;

    saveBtn.classList.remove('btn-warn');
    saveBtn.classList.add('btn-primary');
    saveBtn.textContent = defaultSaveButtonLabel();

    if (!Number.isFinite(startMs) || !Number.isFinite(endMs)) {
      banner.className = 'overlap-banner hidden';
      saveBtn.disabled = false;
      return;
    }

    if (endMs <= startMs) {
      banner.className = 'overlap-banner conflict';
      banner.textContent = '⚠ La fecha de fin debe ser posterior a la fecha de inicio.';
      saveBtn.disabled = true;
      return;
    }

    if (!enabled) {
      banner.className = 'overlap-banner muted-info';
      banner.textContent = 'Campaña en modo pausado: se guarda con sus videos sin ocupar fechas activas.';
      saveBtn.disabled = false;
      return;
    }

    const conflicts = findClientOverlaps(startMs, endMs, enabled);
    if (conflicts.length > 0) {
      const first = conflicts[0];
      const label = first.name && first.name !== first.id
        ? `"${first.name}" (${first.id})`
        : `"${first.id}"`;
      const endParts = formatDateAndTimeParts(first.endAtEpochMs);
      banner.className = 'overlap-banner conflict';
      banner.textContent = conflicts.length === 1
        ? `⚠ La campaña ${label} está vigente/programada hasta el ${endParts.dateStr} a las ${endParts.timeStr}. Elegí "Próximo hueco libre" o reemplazala confirmando al guardar.`
        : `⚠ Las fechas se solapan con ${conflicts.length} campañas (primera: ${label} hasta el ${endParts.dateStr} a las ${endParts.timeStr}). Elegí otro hueco o reemplazalas confirmando al guardar.`;
      saveBtn.disabled = false;
      saveBtn.classList.remove('btn-primary');
      saveBtn.classList.add('btn-warn');
      saveBtn.textContent = state.editorMode === 'reactivate'
        ? 'Reactivar y reemplazar campaña…'
        : 'Reemplazar campaña y publicar…';
      return;
    }

    banner.className = 'overlap-banner ok';
    banner.textContent = `✓ Fechas disponibles (${formatDurationLabel(startMs, endMs)}) · Sin solapamiento con otras campañas.`;
    saveBtn.disabled = false;
  }

  function renderEpochHints() {
    const startMs = parseLocalDateTimeMs($('inputStart').value, { isEnd: false });
    const endMs = parseLocalDateTimeMs($('inputEnd').value, { isEnd: true });
    $('startEpochText').textContent = Number.isFinite(startMs)
      ? `${startMs} ms (${new Date(startMs).toISOString()})`
      : '—';
    $('endEpochText').textContent = Number.isFinite(endMs)
      ? `${endMs} ms (${new Date(endMs).toISOString()})`
      : '—';
    updateOverlapBanner();
    updateJsonPreview();
  }

  function updateJsonPreview() {
    const manifest = state.serverState?.manifest;
    $('jsonPreview').textContent = JSON.stringify(manifest || { schemaVersion: 2, enabled: false, campaigns: [] }, null, 2);
  }

  function renderVariantCard(variant) {
    const cap = variant === 'tv' ? 'Tv' : 'Mobile';
    const slot = state[variant];
    const editing = getEditingCampaign();
    const existing = editing?.assets?.[variant] || null;
    const chip = $(`${variant}StateChip`);
    const metaEl = $(`meta${cap}`);
    const clearBtn = $(`clear${cap}Btn`);
    const videoEl = $(`previewVideo${cap}`);
    const emptyEl = $(`empty${cap}`);

    let info = null;
    if (slot.action === 'replace' && slot.staged) {
      chip.textContent = 'Nuevo listo';
      chip.className = 'chip chip-staged';
      info = {
        filename: slot.staged.stagedFile,
        sizeBytes: slot.staged.sizeBytes,
        sha256: slot.staged.sha256,
        probe: slot.staged.probe,
        previewUrl: slot.staged.previewUrl
      };
      clearBtn.classList.remove('hidden');
    } else if (slot.action === 'keep' && existing && existing.exists) {
      chip.textContent = 'Guardado';
      chip.className = 'chip chip-ok';
      info = existing;
      clearBtn.classList.remove('hidden');
    } else if (slot.action === 'keep' && existing && !existing.exists) {
      chip.textContent = 'Falta archivo';
      chip.className = 'chip chip-warn';
      clearBtn.classList.remove('hidden');
    } else {
      chip.textContent = 'Sin video';
      chip.className = 'chip chip-muted';
      clearBtn.classList.add('hidden');
    }

    if (!info) {
      metaEl.classList.add('hidden');
      metaEl.innerHTML = '';
      videoEl.removeAttribute('src');
      videoEl.load();
      videoEl.classList.add('hidden');
      emptyEl.classList.remove('hidden');
      return;
    }

    const badges = [];
    if (info.sizeBytes != null) badges.push(formatBytes(info.sizeBytes));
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

  function renderTimeline() {
    const wrap = $('scheduleTimelineWrap');
    const strip = $('scheduleTimeline');
    const now = state.serverState?.serverTimeMs || Date.now();
    const upcoming = getCampaigns()
      .filter((c) => c.enabled && c.endAtEpochMs >= now)
      .sort((a, b) => a.startAtEpochMs - b.startAtEpochMs);

    if (upcoming.length === 0) {
      wrap.classList.add('hidden');
      strip.innerHTML = '';
      return;
    }

    wrap.classList.remove('hidden');
    const parts = [];
    upcoming.forEach((c, idx) => {
      if (idx === 0 && c.startAtEpochMs > now + 60_000) {
        parts.push(`<div class="timeline-gap">Default ahora (${formatDurationLabel(now, c.startAtEpochMs)})</div>`);
      } else if (idx > 0 && c.startAtEpochMs > upcoming[idx - 1].endAtEpochMs + 60_000) {
        parts.push(`<div class="timeline-gap">Default (${formatDurationLabel(upcoming[idx - 1].endAtEpochMs, c.startAtEpochMs)})</div>`);
      }
      const isActive = c.status === 'ACTIVE';
      parts.push(`
        <div class="timeline-item ${isActive ? 'is-active' : ''}" data-select-campaign="${escapeHtml(c.id)}" style="border-left-color:${escapeHtml(androidHexToCssColor(c.backgroundColorHex || DEFAULT_BG))}">
          <div class="campaign-name-line">
            <strong class="small">${escapeHtml(c.name || c.id)}</strong>
            <span class="pill ${isActive ? 'pill-active' : 'pill-scheduled'}">${isActive ? 'ACTIVA' : 'FUTURA'}</span>
          </div>
          <span class="muted small">${escapeHtml(formatLocalDateTime(c.startAtEpochMs))} → ${escapeHtml(formatLocalDateTime(c.endAtEpochMs))}</span>
        </div>
      `);
    });
    strip.innerHTML = parts.join('');
  }

  function renderCampaignList() {
    const campaigns = getCampaigns();
    const counts = {
      ALL: campaigns.length,
      ACTIVE: campaigns.filter((c) => c.status === 'ACTIVE').length,
      SCHEDULED: campaigns.filter((c) => c.status === 'SCHEDULED').length,
      DISABLED: campaigns.filter((c) => c.status === 'DISABLED').length,
      EXPIRED: campaigns.filter((c) => c.status === 'EXPIRED').length
    };

    $('campaignStatsRow').innerHTML = `
      <span class="stat-chip">Total: ${counts.ALL}</span>
      <span class="stat-chip">Activa: ${counts.ACTIVE}</span>
      <span class="stat-chip">Programadas: ${counts.SCHEDULED}</span>
      <span class="stat-chip">Pausadas: ${counts.DISABLED}</span>
      <span class="stat-chip">Vencidas: ${counts.EXPIRED}</span>
    `;

    document.querySelectorAll('.tab-btn[data-filter]').forEach((btn) => {
      const f = btn.getAttribute('data-filter');
      btn.classList.toggle('active', f === state.filter);
    });

    const visible = state.filter === 'ALL'
      ? campaigns
      : campaigns.filter((c) => c.status === state.filter);

    const listEl = $('campaignList');
    if (visible.length === 0) {
      listEl.innerHTML = `<div class="campaign-empty">${
        campaigns.length === 0
          ? 'Todavía no hay campañas guardadas. Creá la primera en el formulario de abajo.'
          : 'No hay campañas en esta categoría.'
      }</div>`;
      return;
    }

    listEl.innerHTML = visible.map((c) => {
      const st = STATUS_META[c.status] || STATUS_META.UNCONFIGURED;
      const selected = state.editingId === c.id && state.editorMode !== 'create';
      const hasMobile = Boolean(c.assets?.mobile?.exists);
      const hasTv = Boolean(c.assets?.tv?.exists);
      const hasMobilePrompt = Boolean(c.mobilePrompt && c.mobilePrompt.trim());
      const hasTvPrompt = Boolean(c.tvPrompt && c.tvPrompt.trim());
      const hasAnyPrompt = hasMobilePrompt || hasTvPrompt;
      const canReactivate = c.status === 'EXPIRED' || c.status === 'DISABLED';
      return `
        <article class="campaign-row ${selected ? 'selected' : ''} status-${escapeHtml(c.status.toLowerCase())}">
          <div class="campaign-main">
            <div class="campaign-swatch" style="background:${escapeHtml(androidHexToCssColor(c.backgroundColorHex || DEFAULT_BG))}" title="${escapeHtml(c.backgroundColorHex || DEFAULT_BG)}"></div>
            <div class="campaign-name-block">
              <div class="campaign-name-line">
                <span class="campaign-name">${escapeHtml(c.name || c.id)}</span>
                <span class="pill ${st.cls}">${st.label}</span>
              </div>
              <div class="mono muted small">${escapeHtml(c.id)} · v${escapeHtml(c.version)}</div>
            </div>
          </div>

          <div class="campaign-dates">
            <div><strong>Inicio:</strong> ${escapeHtml(formatLocalDateTime(c.startAtEpochMs))}</div>
            <div><strong>Fin:</strong> ${escapeHtml(formatLocalDateTime(c.endAtEpochMs))} <span class="muted">(${escapeHtml(formatDurationLabel(c.startAtEpochMs, c.endAtEpochMs))})</span></div>
          </div>

          <div class="campaign-variants">
            <span class="chip ${hasMobile ? 'chip-ok' : 'chip-muted'}">Móvil ${hasMobile ? '✓' : '—'}</span>
            <span class="chip ${hasTv ? 'chip-ok' : 'chip-muted'}">TV ${hasTv ? '✓' : '—'}</span>
            ${hasAnyPrompt ? '<span class="chip chip-staged" title="Esta campaña tiene prompts guardados">Prompts ✓</span>' : ''}
          </div>

          <div class="campaign-actions">
            ${hasAnyPrompt ? `<button type="button" class="btn btn-chip" data-action="toggle-prompts" data-id="${escapeHtml(c.id)}">Ver prompts</button>` : ''}
            <button type="button" class="btn btn-ghost btn-sm" data-action="edit" data-id="${escapeHtml(c.id)}">Editar</button>
            ${canReactivate ? `<button type="button" class="btn btn-reactivate btn-sm" data-action="reactivate" data-id="${escapeHtml(c.id)}">Reactivar</button>` : ''}
            ${c.status !== 'EXPIRED' ? `<button type="button" class="btn btn-ghost btn-sm" data-action="toggle" data-id="${escapeHtml(c.id)}" data-next-enabled="${c.enabled ? '0' : '1'}">${c.enabled ? 'Pausar' : 'Habilitar'}</button>` : ''}
            <button type="button" class="btn btn-danger-outline btn-sm" data-action="delete" data-id="${escapeHtml(c.id)}">Eliminar</button>
          </div>

          ${hasAnyPrompt ? `
            <div class="campaign-row-prompts hidden" id="rowPrompts_${escapeHtml(c.id)}">
              <div class="row-prompt-grid">
                ${hasMobilePrompt ? `
                  <div class="row-prompt-box">
                    <div class="row-prompt-header">
                      <span>Prompt Móvil</span>
                      <button type="button" class="btn btn-chip" data-copy-campaign="${escapeHtml(c.id)}" data-copy-variant="mobile">Copiar</button>
                    </div>
                    <pre class="row-prompt-text">${escapeHtml(c.mobilePrompt)}</pre>
                  </div>
                ` : ''}
                ${hasTvPrompt ? `
                  <div class="row-prompt-box">
                    <div class="row-prompt-header">
                      <span>Prompt Android TV</span>
                      <button type="button" class="btn btn-chip" data-copy-campaign="${escapeHtml(c.id)}" data-copy-variant="tv">Copiar</button>
                    </div>
                    <pre class="row-prompt-text">${escapeHtml(c.tvPrompt)}</pre>
                  </div>
                ` : ''}
              </div>
            </div>
          ` : ''}
        </article>
      `;
    }).join('');
  }

  function enterCreateMode({ scroll = false } = {}) {
    state.editorMode = 'create';
    state.editingId = null;
    state.mobile = { action: 'clear', staged: null };
    state.tv = { action: 'clear', staged: null };

    $('editorHeading').textContent = 'Nueva campaña';
    $('editorModeBadge').textContent = 'CREACIÓN';
    $('editorModeBadge').className = 'pill pill-scheduled';
    $('editorSubheading').innerHTML = 'Programá una nueva campaña en una ventana libre. Se actualiza <code>splash_manifest.json</code> automáticamente.';
    $('cancelEditBtn').classList.add('hidden');
    $('saveCampaignBtn').textContent = 'Crear y publicar campaña';

    $('inputName').value = '';
    $('inputId').value = '';
    delete $('inputId').dataset.touched;
    $('inputId').disabled = false;
    $('inputVersion').value = '1';
    $('inputEnabled').checked = true;
    $('inputBgHex').value = DEFAULT_BG;
    $('inputMobilePrompt').value = '';
    $('inputTvPrompt').value = '';
    $('promptDrawerMobile').open = false;
    $('promptDrawerTv').open = false;
    updatePromptUi('mobile');
    updatePromptUi('tv');

    const freeSlot = computeNextFreeWindow(7);
    $('inputStart').value = toLocalDateTimeValue(freeSlot.startMs);
    $('inputEnd').value = toLocalDateTimeValue(freeSlot.endMs);
    $('formError').classList.add('hidden');

    applyStageColors();
    renderEpochHints();
    renderVariantCard('mobile');
    renderVariantCard('tv');
    renderCampaignList();
    if (scroll) $('editorSection').scrollIntoView({ behavior: 'smooth', block: 'start' });
  }

  function enterEditMode(campaignId, { reactivate = false, scroll = true } = {}) {
    const campaign = getCampaigns().find((c) => c.id === campaignId);
    if (!campaign) return;

    state.editorMode = reactivate ? 'reactivate' : 'edit';
    state.editingId = campaign.id;
    state.mobile = { action: campaign.assets?.mobile ? 'keep' : 'clear', staged: null };
    state.tv = { action: campaign.assets?.tv ? 'keep' : 'clear', staged: null };

    $('editorHeading').textContent = reactivate
      ? `Reactivar: ${campaign.name || campaign.id}`
      : `Editar: ${campaign.name || campaign.id}`;
    $('editorModeBadge').textContent = reactivate ? 'REACTIVACIÓN' : 'EDICIÓN';
    $('editorModeBadge').className = reactivate ? 'pill pill-active' : 'pill pill-scheduled';
    $('editorSubheading').textContent = reactivate
      ? 'Elegí las nuevas fechas de vigencia. Los videos MP4 guardados se reutilizan automáticamente salvo que subas reemplazos.'
      : 'Modificá fechas, estado, color o videos. Al guardar se actualiza splash_manifest.json de forma atómica.';
    $('cancelEditBtn').classList.remove('hidden');
    $('saveCampaignBtn').textContent = reactivate ? 'Reactivar y publicar campaña' : 'Guardar cambios';

    $('inputName').value = campaign.name || campaign.id;
    $('inputId').value = campaign.id;
    $('inputId').disabled = true;
    const autoInc = $('inputAutoIncrement').checked;
    $('inputVersion').value = (autoInc || reactivate) ? campaign.version + 1 : campaign.version;
    $('inputEnabled').checked = reactivate ? true : Boolean(campaign.enabled);
    $('inputBgHex').value = campaign.backgroundColorHex || DEFAULT_BG;
    $('inputMobilePrompt').value = campaign.mobilePrompt || '';
    $('inputTvPrompt').value = campaign.tvPrompt || '';
    $('promptDrawerMobile').open = false;
    $('promptDrawerTv').open = false;
    updatePromptUi('mobile');
    updatePromptUi('tv');

    if (reactivate) {
      const freeSlot = computeNextFreeWindow(7);
      $('inputStart').value = toLocalDateTimeValue(freeSlot.startMs);
      $('inputEnd').value = toLocalDateTimeValue(freeSlot.endMs);
    } else {
      $('inputStart').value = toLocalDateTimeValue(campaign.startAtEpochMs);
      $('inputEnd').value = toLocalDateTimeValue(campaign.endAtEpochMs);
    }

    $('formError').classList.add('hidden');
    applyStageColors();
    renderEpochHints();
    renderVariantCard('mobile');
    renderVariantCard('tv');
    renderCampaignList();
    if (scroll) $('editorSection').scrollIntoView({ behavior: 'smooth', block: 'start' });
  }

  function hydrateFromState(data, { resetEditor = false } = {}) {
    state.serverState = data;

    const active = (data.campaigns || []).find((c) => c.status === 'ACTIVE');
    const next = (data.campaigns || []).find((c) => c.status === 'SCHEDULED');
    const badge = $('statusBadge');
    if (active) {
      badge.textContent = `ACTIVA: ${active.name || active.id}`;
      badge.className = 'pill pill-active';
    } else if (next) {
      badge.textContent = `PRÓXIMA: ${next.name || next.id}`;
      badge.className = 'pill pill-scheduled';
    } else {
      const meta = STATUS_META[data.status] || STATUS_META.UNCONFIGURED;
      badge.textContent = meta.label;
      badge.className = `pill ${meta.cls}`;
    }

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

    renderTimeline();
    renderCampaignList();
    updateJsonPreview();

    if (resetEditor) {
      if (state.editingId && getCampaigns().some((c) => c.id === state.editingId)) {
        enterEditMode(state.editingId, { reactivate: false, scroll: false });
      } else {
        enterCreateMode({ scroll: false });
      }
    } else if (state.editorMode === 'create' && !$('inputStart').value) {
      enterCreateMode({ scroll: false });
    } else {
      updateOverlapBanner();
    }
  }

  async function loadState({ resetEditor = false } = {}) {
    const data = await apiFetch('/api/splash/state');
    hydrateFromState(data, { resetEditor });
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
      await loadState({ resetEditor: true });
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

  $('newCampaignBtn').addEventListener('click', () => enterCreateMode({ scroll: true }));
  $('cancelEditBtn').addEventListener('click', () => enterCreateMode({ scroll: false }));

  document.querySelectorAll('.tab-btn[data-filter]').forEach((btn) => {
    btn.addEventListener('click', () => {
      state.filter = btn.getAttribute('data-filter') || 'ALL';
      renderCampaignList();
    });
  });

  $('scheduleTimeline').addEventListener('click', (ev) => {
    const item = ev.target.closest('[data-select-campaign]');
    if (!item) return;
    enterEditMode(item.getAttribute('data-select-campaign'), { reactivate: false, scroll: true });
  });

  $('campaignList').addEventListener('click', async (ev) => {
    const btn = ev.target.closest('[data-action]');
    if (!btn) return;
    const action = btn.getAttribute('data-action');
    const id = btn.getAttribute('data-id');
    if (!id) return;

    if (action === 'toggle-prompts') {
      const drawer = $(`rowPrompts_${id}`);
      if (drawer) {
        const nowHidden = drawer.classList.toggle('hidden');
        btn.textContent = nowHidden ? 'Ver prompts' : 'Ocultar prompts';
      }
      return;
    }
    if (action === 'edit') {
      enterEditMode(id, { reactivate: false, scroll: true });
      return;
    }
    if (action === 'reactivate') {
      enterEditMode(id, { reactivate: true, scroll: true });
      return;
    }
    if (action === 'toggle') {
      const nextEnabled = btn.getAttribute('data-next-enabled') === '1';
      const campaign = getCampaigns().find((c) => c.id === id);
      const executeToggle = async (forceOverride = false) => {
        btn.disabled = true;
        try {
          const updated = await apiFetch(`/api/splash/campaigns/${encodeURIComponent(id)}/toggle`, {
            method: 'POST',
            body: JSON.stringify({ enabled: nextEnabled, forceOverride })
          });
          hydrateFromState(updated, { resetEditor: state.editingId === id });
          const replacedNote = updated.overriddenCampaigns?.length
            ? ` (reemplazó ${updated.overriddenCampaigns.length} campaña${updated.overriddenCampaigns.length > 1 ? 's' : ''})`
            : '';
          showToast(
            nextEnabled ? `Campaña "${campaign?.name || id}" habilitada${replacedNote}.` : `Campaña "${campaign?.name || id}" pausada.`,
            'ok'
          );
        } catch (err) {
          if (err.status === 409 && !forceOverride && (err.data?.conflicts?.length || err.data?.conflict)) {
            const serverConflicts = err.data.conflicts || [err.data.conflict];
            openOverrideDialog({
              conflicts: serverConflicts,
              targetStartMs: campaign?.startAtEpochMs,
              targetLabel: campaign?.name || id,
              onConfirm: () => executeToggle(true)
            });
            return;
          }
          showToast(err.message, 'err');
        } finally {
          btn.disabled = false;
        }
      };

      if (nextEnabled && campaign) {
        const conflicts = findClientOverlaps(campaign.startAtEpochMs, campaign.endAtEpochMs, true, { excludeId: id });
        if (conflicts.length > 0) {
          openOverrideDialog({
            conflicts,
            targetStartMs: campaign.startAtEpochMs,
            targetLabel: campaign.name || id,
            onConfirm: () => executeToggle(true)
          });
          return;
        }
      }
      await executeToggle(false);
      return;
    }
    if (action === 'delete') {
      const campaign = getCampaigns().find((c) => c.id === id);
      const label = campaign?.name || id;
      if (!window.confirm(`¿Eliminar definitivamente la campaña "${label}" (${id}) y borrar sus archivos MP4?`)) {
        return;
      }
      btn.disabled = true;
      try {
        const updated = await apiFetch(`/api/splash/campaigns/${encodeURIComponent(id)}`, {
          method: 'DELETE'
        });
        const wasEditingDeleted = state.editingId === id;
        if (wasEditingDeleted) {
          state.editingId = null;
          state.editorMode = 'create';
        }
        hydrateFromState(updated, { resetEditor: wasEditingDeleted });
        showToast(`Campaña "${label}" eliminada.`, 'ok');
      } catch (err) {
        showToast(err.message, 'err');
      } finally {
        btn.disabled = false;
      }
    }
  });

  $('inputName').addEventListener('input', () => {
    if (state.editorMode === 'create' && !$('inputId').dataset.touched) {
      $('inputId').value = slugify($('inputName').value);
    }
  });

  $('inputId').addEventListener('input', () => {
    $('inputId').dataset.touched = $('inputId').value.trim() ? '1' : '';
    const val = $('inputId').value.trim();
    const hint = $('idHint');
    if (val && !SLUG_REGEX.test(val)) {
      hint.textContent = 'Slug inválido: solo letras, números, "-" o "_".';
      hint.classList.add('error');
    } else {
      hint.textContent = 'Solo letras, números, "-" o "_".';
      hint.classList.remove('error');
    }
  });

  $('inputEnabled').addEventListener('change', updateOverlapBanner);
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
      const preset = btn.getAttribute('data-preset');
      const now = new Date();
      if (preset === 'today') {
        $('inputStart').value = toLocalDateTimeValue(now.getTime());
        $('inputEnd').value = toLocalDateTimeValue(endOfDayLocal(now));
      } else {
        const days = Number(preset);
        const startMs = parseLocalDateTimeMs($('inputStart').value) || now.getTime();
        const startDate = new Date(startMs);
        const endDate = new Date(startDate.getTime() + (days - 1) * 86_400_000);
        $('inputStart').value = toLocalDateTimeValue(startMs);
        $('inputEnd').value = toLocalDateTimeValue(endOfDayLocal(endDate));
      }
      renderEpochHints();
    });
  });

  $('btnNextFreeSlot').addEventListener('click', () => {
    const startMs = parseLocalDateTimeMs($('inputStart').value);
    const endMs = parseLocalDateTimeMs($('inputEnd').value, { isEnd: true });
    const currentDays = Number.isFinite(startMs) && Number.isFinite(endMs) && endMs > startMs
      ? Math.max(1, Math.round((endMs - startMs) / 86_400_000))
      : 7;
    const slot = computeNextFreeWindow(currentDays);
    $('inputStart').value = toLocalDateTimeValue(slot.startMs);
    $('inputEnd').value = toLocalDateTimeValue(slot.endMs);
    renderEpochHints();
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

  $('inputMobilePrompt').addEventListener('input', () => updatePromptUi('mobile'));
  $('inputTvPrompt').addEventListener('input', () => updatePromptUi('tv'));

  $('copyJsonBtn').addEventListener('click', async () => {
    try {
      await copyTextToClipboard($('jsonPreview').textContent);
      showToast('JSON copiado al portapapeles.', 'ok');
    } catch {
      showToast('No se pudo copiar el JSON.', 'err');
    }
  });

  document.addEventListener('click', async (ev) => {
    const copyInputBtn = ev.target.closest('[data-copy-input]');
    if (copyInputBtn) {
      ev.preventDefault();
      ev.stopPropagation();
      const inputEl = $(copyInputBtn.getAttribute('data-copy-input'));
      const label = copyInputBtn.getAttribute('data-copy-label') || 'Prompt';
      const val = inputEl?.value?.trim() || '';
      if (!val) {
        showToast('No hay texto para copiar.', 'err');
        return;
      }
      try {
        await copyTextToClipboard(val);
        showToast(`${label} copiado al portapapeles.`, 'ok');
      } catch {
        showToast('No se pudo copiar el prompt.', 'err');
      }
      return;
    }

    const copyCampaignBtn = ev.target.closest('[data-copy-campaign]');
    if (copyCampaignBtn) {
      const cid = copyCampaignBtn.getAttribute('data-copy-campaign');
      const variant = copyCampaignBtn.getAttribute('data-copy-variant');
      const c = getCampaigns().find((item) => item.id === cid);
      const val = variant === 'tv' ? (c?.tvPrompt || '') : (c?.mobilePrompt || '');
      if (!val.trim()) {
        showToast('No hay prompt guardado para esta variante.', 'err');
        return;
      }
      try {
        await copyTextToClipboard(val);
        showToast(`Prompt ${variant === 'tv' ? 'TV' : 'móvil'} de "${c?.name || cid}" copiado.`, 'ok');
      } catch {
        showToast('No se pudo copiar el prompt.', 'err');
      }
      return;
    }

    const target = ev.target.closest('[data-copy]');
    if (!target) return;
    try {
      await copyTextToClipboard(target.getAttribute('data-copy'));
      showToast('SHA-256 copiado.', 'ok');
    } catch {
      showToast('No se pudo copiar el hash.', 'err');
    }
  });

  $('campaignForm').addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const errEl = $('formError');
    errEl.classList.add('hidden');

    const id = $('inputId').value.trim();
    const name = $('inputName').value.trim() || id;
    const version = Number.parseInt($('inputVersion').value, 10) || 1;
    const enabled = $('inputEnabled').checked;
    const backgroundColorHex = $('inputBgHex').value.trim() || DEFAULT_BG;
    const startAtEpochMs = parseLocalDateTimeMs($('inputStart').value, { isEnd: false });
    const endAtEpochMs = parseLocalDateTimeMs($('inputEnd').value, { isEnd: true });

    if (!SLUG_REGEX.test(id)) {
      errEl.textContent = 'El ID debe contener solo letras, números, "-" o "_".';
      errEl.classList.remove('hidden');
      return;
    }
    if (!Number.isFinite(startAtEpochMs) || !Number.isFinite(endAtEpochMs) || endAtEpochMs <= startAtEpochMs) {
      errEl.textContent = 'La fecha de fin debe ser posterior a la fecha de inicio.';
      errEl.classList.remove('hidden');
      return;
    }
    const submitCampaign = async (forceOverride = false) => {
      const payload = {
        id,
        name,
        version,
        enabled,
        backgroundColorHex,
        startAtEpochMs,
        endAtEpochMs,
        mobilePrompt: $('inputMobilePrompt').value.trim() || null,
        tvPrompt: $('inputTvPrompt').value.trim() || null,
        forceOverride,
        mobileAction: state.mobile.action,
        mobileStagedFile: state.mobile.staged?.stagedFile ?? null,
        tvAction: state.tv.action,
        tvStagedFile: state.tv.staged?.stagedFile ?? null
      };

      const btn = $('saveCampaignBtn');
      btn.disabled = true;
      try {
        let updated;
        if (state.editorMode === 'create') {
          updated = await apiFetch('/api/splash/campaigns', {
            method: 'POST',
            body: JSON.stringify(payload)
          });
          state.editingId = id;
          state.editorMode = 'edit';
        } else if (state.editorMode === 'reactivate') {
          updated = await apiFetch(`/api/splash/campaigns/${encodeURIComponent(state.editingId)}/reactivate`, {
            method: 'POST',
            body: JSON.stringify(payload)
          });
          state.editorMode = 'edit';
        } else {
          updated = await apiFetch(`/api/splash/campaigns/${encodeURIComponent(state.editingId)}`, {
            method: 'PUT',
            body: JSON.stringify(payload)
          });
        }
        const replaced = updated.overriddenCampaigns || [];
        const replacedSuffix = replaced.length > 0
          ? ` (reemplazó: ${replaced.map((r) => r.name || r.id).join(', ')})`
          : '';
        showToast(`Campaña "${name}" guardada y publicada${replacedSuffix}.`, 'ok');
        delete $('inputId').dataset.touched;
        hydrateFromState(updated, { resetEditor: true });
      } catch (err) {
        if (err.status === 409 && !forceOverride && (err.data?.conflicts?.length || err.data?.conflict)) {
          const serverConflicts = err.data.conflicts || [err.data.conflict];
          openOverrideDialog({
            conflicts: serverConflicts,
            targetStartMs: startAtEpochMs,
            targetLabel: name,
            onConfirm: () => submitCampaign(true)
          });
          return;
        }
        errEl.textContent = err.message;
        errEl.classList.remove('hidden');
      } finally {
        btn.disabled = false;
        updateOverlapBanner();
      }
    };

    const conflicts = findClientOverlaps(startAtEpochMs, endAtEpochMs, enabled);
    if (conflicts.length > 0) {
      openOverrideDialog({
        conflicts,
        targetStartMs: startAtEpochMs,
        targetLabel: name,
        onConfirm: () => submitCampaign(true)
      });
      return;
    }

    await submitCampaign(false);
  });

  bindDropzone('mobile');
  bindDropzone('tv');

  (async () => {
    try {
      await apiFetch('/api/auth/me');
      showDashboardView();
      await loadState({ resetEditor: true });
    } catch {
      showLoginView();
    }
  })();
})();
