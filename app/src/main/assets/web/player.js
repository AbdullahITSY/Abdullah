/* VDM Modular Web Player Controller (100% Offline, Real Server APIs + Local Test Mode fallback) */
(function () {
  'use strict';

  const STORAGE_KEY = 'vdm_web_player_prefs_v1';
  const ASPECT_MODES = ['fit', 'fill', 'zoom', '16-9'];
  const ASPECT_LABELS = { 'fit': 'Fit', 'fill': 'Fill', 'zoom': 'Zoom', '16-9': '16:9' };
  const SPEED_OPTIONS = [0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0];
  const STATUS_POLL_INTERVAL_MS = 1500;
  const MAX_HLS_RECOVERIES = 3;

  const el = (id) => document.getElementById(id);
  const video = el('videoEl');
  const gestureLayer = el('gestureLayer');
  const brightnessDimmer = el('brightnessDimmer');
  const subtitleCue = el('subtitleCue');
  const seekWrap = el('seekWrap');
  const vdmSeekFrame = el('vdmSeekFrame');
  const seekTooltip = el('seekTooltip');
  const gestureHud = el('gestureHud');
  const statusOverlay = el('statusOverlay');
  const statusSpinner = el('statusSpinner');
  const statusText = el('statusText');
  const openExplorerEmptyBtn = el('openExplorerEmptyBtn');

  // Detect Server Mode prefix (/s/<token>)
  const pathMatch = window.location.pathname.match(/^(\/s\/[^/]+)/);
  const apiBase = pathMatch ? pathMatch[1] : '';
  const queryToken = new URLSearchParams(window.location.search).get('token') || '';
  const isServerMode = Boolean(apiBase || queryToken || window.location.protocol.startsWith('http'));

  const authHeaders = () => queryToken ? { 'Authorization': `Bearer ${queryToken}` } : {};
  const withToken = (url) => {
    if (!url || !queryToken || url.includes('token=')) return url;
    return url + (url.includes('?') ? '&' : '?') + 'token=' + encodeURIComponent(queryToken);
  };

  let activeMetaHandler = null;
  let activeObjectUrl = null;
  let activeSubtitleUrl = null;
  let activeTrackEl = null;
  let statusAbortController = null;
  let explorerAbortController = null;
  let subtitleAbortController = null;
  let statusPollTimer = null;
  let hlsRecoveryCount = 0;

  const state = {
    controlsVisible: true,
    activeFile: null,
    activeDownloadId: null,
    activeStreamUrl: null,
    sessionEpoch: -1,
    isLiveHls: false,
    hlsInstance: null,
    aspectIdx: 0,
    speed: 1.0,
    volume: 100,
    muted: false,
    brightness: 100,
    eqPreset: 'Balanced',
    eqGains: [0, 0, 0, 0, 0],
    atmosEnabled: true,
    atmosProfile: 'Movies',
    subCues: [],
    subOffsetSec: 0,
    subSizePx: 24,
    subBgOpacity: 0.58,
    explorerPath: '',
    explorerItems: [],
    explorerVideos: [],
    explorerOpen: false,
    settingsOpen: false,
    scrubbing: false,
    autoplayTimer: null,
    autoplayLeft: 5,
    autoplayNextItem: null,
    hudTimer: null,
    lastSyncPushMs: 0,
    hasAppliedResumeOffset: false,
    prebufferGateActive: false,
    serverProgressRatio: 1.0,
    dspBypassed: false,
    lastPlaybackError: null,
    isClosing: false,
  };

  const dsp = new window.VdmAudioDspEngine({
    onBypassChange: (bypassed, reason) => {
      state.dspBypassed = bypassed;
      if (bypassed) {
        // Ensure native HTML5 volume/mute takes over immediately
        video.volume = state.muted ? 0 : Math.min(1, state.volume / 100);
        video.muted = state.muted;
        if (reason) showHud('DSP bypassed — native audio active');
      } else {
        video.volume = 1.0;
        video.muted = state.muted;
      }
    },
  });

  function loadPrefs() {
    try {
      const raw = localStorage.getItem(STORAGE_KEY);
      if (!raw) return;
      const p = JSON.parse(raw);
      if (typeof p.volume === 'number') state.volume = Math.max(0, Math.min(200, p.volume));
      if (typeof p.speed === 'number') state.speed = p.speed;
      if (typeof p.aspectIdx === 'number') state.aspectIdx = p.aspectIdx % ASPECT_MODES.length;
      if (Array.isArray(p.eqGains) && p.eqGains.length === 5) state.eqGains = p.eqGains;
      if (p.eqPreset) state.eqPreset = p.eqPreset;
      if (typeof p.atmosEnabled === 'boolean') state.atmosEnabled = p.atmosEnabled;
      if (p.atmosProfile && window.VDM_ATMOS_PROFILES[p.atmosProfile]) state.atmosProfile = p.atmosProfile;
      if (typeof p.subSizePx === 'number') state.subSizePx = p.subSizePx;
      if (typeof p.subBgOpacity === 'number') state.subBgOpacity = p.subBgOpacity;
    } catch (_) {}
  }

  function savePrefs() {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify({
        volume: state.volume,
        speed: state.speed,
        aspectIdx: state.aspectIdx,
        eqGains: state.eqGains,
        eqPreset: state.eqPreset,
        atmosEnabled: state.atmosEnabled,
        atmosProfile: state.atmosProfile,
        subSizePx: state.subSizePx,
        subBgOpacity: state.subBgOpacity,
      }));
    } catch (_) {}
  }

  function formatTime(sec) {
    if (!Number.isFinite(sec) || sec < 0) return '00:00:00';
    const s = Math.floor(sec);
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const r = s % 60;
    return [h, m, r].map((n) => String(n).padStart(2, '0')).join(':');
  }

  function formatBytes(bytes) {
    if (!bytes || bytes <= 0) return '0 B';
    const units = ['B', 'KB', 'MB', 'GB', 'TB'];
    const i = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)));
    return (bytes / Math.pow(1024, i)).toFixed(i === 0 ? 0 : 1) + ' ' + units[i];
  }

  function showHud(text) {
    if (!gestureHud) return;
    gestureHud.textContent = text;
    gestureHud.classList.add('visible');
    clearTimeout(state.hudTimer);
    state.hudTimer = setTimeout(() => gestureHud.classList.remove('visible'), 1200);
  }

  function setControlsVisible(vis) {
    state.controlsVisible = Boolean(vis);
    document.body.classList.toggle('controls-hidden', !state.controlsVisible);
  }

  function toggleControls() {
    setControlsVisible(!state.controlsVisible);
  }

  function showStatus(msg, showSpinner = true, showExplorerBtn = false) {
    if (statusText) statusText.textContent = msg;
    if (statusSpinner) statusSpinner.style.display = showSpinner ? 'block' : 'none';
    if (openExplorerEmptyBtn) openExplorerEmptyBtn.style.display = showExplorerBtn ? 'inline-flex' : 'none';
    if (statusOverlay) statusOverlay.classList.add('visible');
  }

  function hideStatus() {
    if (statusOverlay) statusOverlay.classList.remove('visible');
  }

  function ensureDsp() {
    if (state.dspBypassed) return;
    const active = dsp.attach(video);
    if (active) {
      dsp.resumeIfSuspended();
      dsp.eqGains = state.eqGains.slice();
      dsp.preset = state.eqPreset;
      dsp.setAtmos(state.atmosEnabled, state.atmosProfile);
      dsp.setVolume(state.volume, state.muted);
      video.volume = 1.0;
    } else {
      video.volume = state.muted ? 0 : Math.min(1, state.volume / 100);
      video.muted = state.muted;
    }
  }

  function applyAspect() {
    const mode = ASPECT_MODES[state.aspectIdx] || 'fit';
    video.className = `aspect-${mode}`;
    el('aspectBtn').textContent = ASPECT_LABELS[mode] || 'Fit';
  }

  function applySpeed(spd) {
    state.speed = Number(spd) || 1.0;
    video.playbackRate = state.speed;
    el('speedBtn').textContent = `${state.speed.toFixed(state.speed % 1 === 0 ? 1 : 2)}x`;
    renderSpeedChips();
    savePrefs();
    pushSyncPosition(true);
  }

  function applyVolume(pct, muted = state.muted) {
    state.volume = Math.max(0, Math.min(200, Math.round(pct)));
    state.muted = Boolean(muted);
    el('volumeSlider').value = String(state.volume);
    el('volumeLabel').textContent = state.muted ? 'Mute' : `${state.volume}%`;
    if (dsp.isActive()) {
      video.volume = 1.0;
      video.muted = state.muted;
      dsp.setVolume(state.volume, state.muted);
    } else {
      video.volume = state.muted ? 0 : Math.min(1, state.volume / 100);
      video.muted = state.muted;
    }
    savePrefs();
  }

  function applyBrightness(pct) {
    state.brightness = Math.max(20, Math.min(100, Math.round(pct)));
    brightnessDimmer.style.opacity = String((100 - state.brightness) / 100 * 0.8);
  }

  function applySubtitleStyle() {
    document.documentElement.style.setProperty('--sub-size', `${state.subSizePx}px`);
    document.documentElement.style.setProperty('--sub-bg-opacity', String(state.subBgOpacity));
    el('subOffsetLabel').textContent = `${state.subOffsetSec >= 0 ? '+' : ''}${state.subOffsetSec.toFixed(1)}s`;
    el('subSizeSlider').value = String(state.subSizePx);
    el('subBgSlider').value = String(Math.round(state.subBgOpacity * 100));
  }

  function togglePlayPause() {
    ensureDsp();
    if (video.paused) {
      video.play().catch((err) => {
        showStatus(`Playback blocked or failed: ${err && err.message ? err.message : 'Click play again'}`, false, true);
      });
    } else {
      video.pause();
    }
  }

  function seekBy(deltaSec) {
    if (!Number.isFinite(video.duration) && !state.isLiveHls) return;
    const target = Math.max(0, Math.min(video.duration || Infinity, (video.currentTime || 0) + deltaSec));
    video.currentTime = target;
    showHud(`${deltaSec > 0 ? '+' : ''}${deltaSec}s`);
    pushSyncPosition(true);
  }

  /* Subtitles (UTF-8 / Arabic Windows-1256 auto-detection + SRT/ASS -> VTT) */
  function decodeSubtitleBytes(arrayBuffer) {
    const bytes = new Uint8Array(arrayBuffer);
    try {
      return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
    } catch (_) {
      try {
        return new TextDecoder('windows-1256').decode(bytes);
      } catch (__) {
        return new TextDecoder('utf-8').decode(bytes);
      }
    }
  }

  function convertSrtOrAssToVtt(text) {
    const clean = text.replace(/^\uFEFF/, '').replace(/\r\n/g, '\n').replace(/\r/g, '\n');
    if (clean.trimStart().startsWith('WEBVTT')) return clean;
    if (clean.includes('[Events]')) {
      const lines = clean.split('\n');
      const out = ['WEBVTT', ''];
      let idx = 1;
      for (const line of lines) {
        const m = line.trim().match(/^Dialogue:\s*\d+,(\d+:\d{2}:\d{2}\.\d{2}),(\d+:\d{2}:\d{2}\.\d{2}),(.*)$/);
        if (!m) continue;
        const suffix = m[3];
        let commas = 0;
        let textStart = -1;
        for (let i = 0; i < suffix.length; i++) {
          if (suffix[i] === ',') {
            commas++;
            if (commas === 7) { textStart = i + 1; break; }
          }
        }
        if (textStart >= 0) {
          const body = suffix.slice(textStart).replace(/\{[^}]*\}/g, '').replace(/\\[Nn]/g, '\n').trim();
          if (body) {
            out.push(String(idx++), `${m[1]}0 --> ${m[2]}0`, body, '');
          }
        }
      }
      return out.join('\n');
    }
    const vttBody = clean.split('\n').map((line) => line.includes('-->') ? line.replace(/,/g, '.') : line).join('\n');
    return `WEBVTT\n\n${vttBody}`;
  }

  function parseSrtOrVtt(text) {
    const vtt = convertSrtOrAssToVtt(text);
    const blocks = vtt.split(/\n{2,}/);
    const cues = [];
    const timeRegex = /(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{3})\s*-->\s*(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{3})/;
    for (const block of blocks) {
      const lines = block.trim().split('\n');
      const idx = lines.findIndex((l) => timeRegex.test(l));
      if (idx === -1) continue;
      const m = lines[idx].match(timeRegex);
      if (!m) continue;
      const start = (parseInt(m[1] || '0', 10) * 3600) + (parseInt(m[2], 10) * 60) + parseInt(m[3], 10) + parseInt(m[4], 10) / 1000;
      const end = (parseInt(m[5] || '0', 10) * 3600) + (parseInt(m[6], 10) * 60) + parseInt(m[7], 10) + parseInt(m[8], 10) / 1000;
      const body = lines.slice(idx + 1).join('\n').replace(/<[^>]+>/g, '').trim();
      if (body) cues.push({ start, end, text: body });
    }
    return cues;
  }

  function clearSubtitleTrack() {
    if (activeTrackEl) {
      try { activeTrackEl.remove(); } catch (_) {}
      activeTrackEl = null;
    }
    if (activeSubtitleUrl) {
      try { URL.revokeObjectURL(activeSubtitleUrl); } catch (_) {}
      activeSubtitleUrl = null;
    }
  }

  function loadSubtitleText(rawText) {
    const vttText = convertSrtOrAssToVtt(rawText);
    state.subCues = parseSrtOrVtt(vttText);
    clearSubtitleTrack();
    try {
      const blob = new Blob([vttText], { type: 'text/vtt;charset=utf-8' });
      activeSubtitleUrl = URL.createObjectURL(blob);
      const track = document.createElement('track');
      track.kind = 'subtitles';
      track.label = 'VDM';
      track.src = activeSubtitleUrl;
      track.default = false;
      // Keep native track hidden so custom RTL-aware overlay renders cleanly without duplicates
      track.addEventListener('load', () => {
        if (track.track) track.track.mode = 'hidden';
      });
      video.appendChild(track);
      activeTrackEl = track;
    } catch (_) {}
    updateActiveSubtitle();
  }

  function updateActiveSubtitle() {
    if (!state.subCues.length) {
      subtitleCue.textContent = '';
      return;
    }
    const t = (video.currentTime || 0) - state.subOffsetSec;
    const hit = state.subCues.find((c) => t >= c.start && t <= c.end);
    const txt = hit ? hit.text : '';
    subtitleCue.textContent = txt;
    subtitleCue.dir = /[\u0600-\u06FF]/.test(txt) ? 'rtl' : 'ltr';
  }

  /* Screenshot PNG */
  function captureScreenshotPng() {
    if (!video.videoWidth || !video.videoHeight) {
      showHud('No video frame');
      return;
    }
    try {
      const canvas = document.createElement('canvas');
      canvas.width = video.videoWidth;
      canvas.height = video.videoHeight;
      const ctx = canvas.getContext('2d');
      ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
      canvas.toBlob((blob) => {
        if (!blob) return;
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `VDM_shot_${Date.now()}.png`;
        a.click();
        setTimeout(() => URL.revokeObjectURL(url), 4000);
        showHud('Screenshot saved (PNG)');
      }, 'image/png');
    } catch (_) {
      showHud('Screenshot blocked by source CORS');
    }
  }

  /* Video Source Loader & Resource Cleanup */
  function abortPendingRequest(controller) {
    if (controller) {
      try { controller.abort(); } catch (_) {}
    }
  }

  function revokeActiveObjectUrl() {
    if (activeObjectUrl) {
      try { URL.revokeObjectURL(activeObjectUrl); } catch (_) {}
      activeObjectUrl = null;
    }
  }

  function removePendingMetaHandler() {
    if (activeMetaHandler) {
      video.removeEventListener('loadedmetadata', activeMetaHandler);
      activeMetaHandler = null;
    }
  }

  function destroyHls() {
    hlsRecoveryCount = 0;
    if (state.hlsInstance) {
      try { state.hlsInstance.destroy(); } catch (_) {}
      state.hlsInstance = null;
    }
  }

  function describeMediaError(err) {
    if (!err) return 'Unable to play video stream.';
    switch (err.code) {
      case 1: return 'Playback aborted.';
      case 2: return 'Network error while loading stream. Check Wi-Fi or Hotspot.';
      case 3: return 'Video decode error. Format or codec may be unsupported by this browser.';
      case 4: return 'Stream format unsupported or source returned an error.';
      default: return err.message || 'Unknown video playback error.';
    }
  }

  function loadSource(streamUrl, title, isLiveHls = false, fileKey = null, startOffsetSec = 0, isLocalBlob = false) {
    cancelAutoplay();
    destroyHls();
    removePendingMetaHandler();
    abortPendingRequest(subtitleAbortController);
    if (!isLocalBlob) revokeActiveObjectUrl();

    state.lastPlaybackError = null;
    state.activeStreamUrl = streamUrl;
    state.activeFile = fileKey || title;
    state.isLiveHls = Boolean(isLiveHls);
    state.hasAppliedResumeOffset = false;
    el('mediaTitle').textContent = title || 'VDM Video';
    showStatus('Loading stream…', true, false);

    // Avoid crossOrigin taint errors on remote/LAN streams; DSP auto-bypasses cleanly if restricted
    video.removeAttribute('crossorigin');

    const finalUrl = isLocalBlob ? streamUrl : withToken(streamUrl);
    if (isLiveHls && window.Hls && window.Hls.isSupported()) {
      const hls = new window.Hls({
        enableWorker: true,
        lowLatencyMode: false,
        maxBufferLength: 60,
        maxMaxBufferLength: 180,
      });
      state.hlsInstance = hls;
      hls.loadSource(finalUrl);
      hls.attachMedia(video);
      hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
        hideStatus();
        if (startOffsetSec > 1 && !state.hasAppliedResumeOffset) {
          state.hasAppliedResumeOffset = true;
          video.currentTime = startOffsetSec;
        }
        ensureDsp();
        video.playbackRate = state.speed;
        video.play().catch(() => {});
      });
      hls.on(window.Hls.Events.ERROR, (_event, data) => {
        if (!data) return;
        if (data.fatal) {
          if (hlsRecoveryCount < MAX_HLS_RECOVERIES) {
            hlsRecoveryCount++;
            if (data.type === window.Hls.ErrorTypes.NETWORK_ERROR) {
              showStatus(`Stream hiccup — reconnecting (${hlsRecoveryCount}/${MAX_HLS_RECOVERIES})…`, true, true);
              hls.startLoad();
              return;
            }
            if (data.type === window.Hls.ErrorTypes.MEDIA_ERROR) {
              showStatus(`Recovering video buffer (${hlsRecoveryCount}/${MAX_HLS_RECOVERIES})…`, true, true);
              hls.recoverMediaError();
              return;
            }
          }
          const detail = data.details || data.type || 'HLS playback failed';
          state.lastPlaybackError = detail;
          destroyHls();
          showStatus(`HLS error: ${detail}. Tap Explorer to switch file or retry.`, false, true);
        }
      });
    } else {
      activeMetaHandler = function onMeta() {
        removePendingMetaHandler();
        hideStatus();
        if (startOffsetSec > 1 && !state.hasAppliedResumeOffset) {
          state.hasAppliedResumeOffset = true;
          video.currentTime = startOffsetSec;
        }
        ensureDsp();
        video.playbackRate = state.speed;
        video.play().catch(() => {});
      };
      video.addEventListener('loadedmetadata', activeMetaHandler, { once: true });
      video.src = finalUrl;
      video.load();
    }
    renderExplorerList();
  }

  /* Server APIs (Non-overlapping abortable polling) */
  function scheduleNextStatusPoll() {
    clearTimeout(statusPollTimer);
    if (!isServerMode || state.isClosing || document.hidden) return;
    statusPollTimer = setTimeout(fetchServerStatus, STATUS_POLL_INTERVAL_MS);
  }

  async function fetchServerStatus() {
    if (!isServerMode || state.isClosing || document.hidden) return;
    abortPendingRequest(statusAbortController);
    const controller = new AbortController();
    statusAbortController = controller;
    try {
      const res = await fetch(withToken(`${apiBase}/api/status`), {
        headers: authHeaders(),
        cache: 'no-store',
        signal: controller.signal,
      });
      if (!res.ok) return;
      const d = await res.json();

      el('networkModeTag').textContent = d.networkMode || (d.connectionMode === 'HOTSPOT' ? 'Hotspot' : 'Wi-Fi');
      const bat = typeof d.battery === 'number' ? d.battery : (typeof d.batteryLevel === 'number' ? d.batteryLevel : 100);
      const charging = Boolean(d.charging || d.isCharging);
      const chip = el('batteryChip');
      chip.textContent = `${bat}%${charging ? ' ⚡' : ''}`;
      chip.classList.toggle('low', Boolean(d.lowBattery || (bat < 15 && !charging)));

      if (d.explorerOnly || !d.active) {
        el('liveDot').style.display = 'none';
        el('mediaStatusMeta').textContent = 'Explorer Mode';
        if (!state.activeStreamUrl) {
          showStatus('Browse Downloads / VDM to play any file', false, true);
          if (!state.explorerOpen) openDrawer('explorer');
        }
        return;
      }

      const pct = Number(d.progressPercent || 0);
      const speedMb = Number(d.speedMbps || 0) / 8.0;
      const liveLabel = d.isLiveHls ? `LIVE • ${Math.round(pct)}% • ${speedMb.toFixed(1)} MB/s` : `${speedMb.toFixed(1)} MB/s`;
      el('liveDot').style.display = d.isLiveHls ? 'inline-block' : 'none';
      el('mediaStatusMeta').textContent = liveLabel;
      state.activeDownloadId = d.downloadId || null;

      if (d.sessionEpoch !== state.sessionEpoch && d.streamUrl) {
        state.sessionEpoch = d.sessionEpoch;
        loadSource(d.streamUrl, d.title || d.fileName, Boolean(d.isLiveHls), d.fileName, Number(d.startOffsetSec || 0));
        if (d.hasSubtitles) {
          abortPendingRequest(subtitleAbortController);
          const subCtrl = new AbortController();
          subtitleAbortController = subCtrl;
          fetch(withToken(`${apiBase}/subtitles.vtt`), { headers: authHeaders(), signal: subCtrl.signal })
            .then((r) => r.ok ? r.arrayBuffer() : null)
            .then((buf) => { if (buf && !subCtrl.signal.aborted) loadSubtitleText(decodeSubtitleBytes(buf)); })
            .catch(() => {});
        }
      }
    } catch (err) {
      if (err && err.name === 'AbortError') return;
      if (!state.activeStreamUrl) {
        showStatus('Connection to phone paused. Retrying…', true, true);
      }
    } finally {
      if (statusAbortController === controller) {
        statusAbortController = null;
      }
      scheduleNextStatusPoll();
    }
  }

  async function pushSyncPosition(force = false) {
    if (!isServerMode || !state.activeFile) return;
    const now = Date.now();
    if (!force && now - state.lastSyncPushMs < 4000) return;
    state.lastSyncPushMs = now;
    try {
      await fetch(withToken(`${apiBase}/api/sync/position`), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', ...authHeaders() },
        body: JSON.stringify({
          downloadId: state.activeDownloadId || '',
          file: state.activeFile,
          currentTime: video.currentTime || 0,
          positionMs: Math.round((video.currentTime || 0) * 1000),
          speed: state.speed,
          subtitleOffset: state.subOffsetSec,
        }),
      });
    } catch (_) {}
  }

  /* Sandboxed Explorer */
  async function loadExplorer(path = '') {
    if (!isServerMode) return;
    abortPendingRequest(explorerAbortController);
    const controller = new AbortController();
    explorerAbortController = controller;
    try {
      const url = withToken(`${apiBase}/api/explorer?path=${encodeURIComponent(path)}`);
      const res = await fetch(url, { headers: authHeaders(), cache: 'no-store', signal: controller.signal });
      if (!res.ok) return;
      const data = await res.json();
      state.explorerPath = data.currentPath || '';
      state.explorerParent = data.parentPath;
      state.explorerItems = Array.isArray(data.items) ? data.items : [];
      state.explorerVideos = state.explorerItems.filter((i) => !i.isDirectory && (i.isVideo || i.isAudio));
      el('expBreadcrumb').textContent = '/' + (state.explorerPath || '');
      renderExplorerList();
    } catch (err) {
      if (err && err.name === 'AbortError') return;
    } finally {
      if (explorerAbortController === controller) {
        explorerAbortController = null;
      }
    }
  }

  function renderExplorerList() {
    const q = (el('expSearchInput').value || '').trim().toLowerCase();
    const list = el('explorerList');
    list.innerHTML = '';
    const filtered = state.explorerItems.filter((i) => !q || (i.name || '').toLowerCase().includes(q));
    if (!filtered.length) {
      const empty = document.createElement('div');
      empty.style.cssText = 'color:var(--text-muted);font-size:13px;text-align:center;padding:18px 0;';
      empty.textContent = 'No files in this folder';
      list.appendChild(empty);
      return;
    }
    for (const item of filtered) {
      const row = document.createElement('div');
      row.className = 'explorer-item' + (item.name === state.activeFile ? ' active' : '');
      const icon = document.createElement('span');
      icon.textContent = item.isDirectory ? '📁' : (item.isVideo ? '🎬' : (item.isAudio ? '🎵' : '📄'));
      const meta = document.createElement('div');
      meta.className = 'exp-meta';
      const name = document.createElement('div');
      name.className = 'exp-name ltr';
      name.textContent = item.name;
      const sub = document.createElement('div');
      sub.className = 'exp-sub ltr';
      sub.textContent = item.isDirectory ? 'Folder' : formatBytes(item.sizeBytes);
      meta.append(name, sub);

      meta.addEventListener('click', () => {
        if (item.isDirectory) {
          loadExplorer(item.path);
        } else if (item.isVideo || item.isAudio) {
          playExplorerItem(item);
        }
      });
      row.append(icon, meta);

      if (!item.isDirectory) {
        const dlBtn = document.createElement('a');
        dlBtn.className = 'opt-chip';
        dlBtn.style.textDecoration = 'none';
        dlBtn.textContent = '⬇';
        dlBtn.title = 'Download to laptop';
        dlBtn.href = withToken(`${apiBase}/api/stream?path=${encodeURIComponent(item.path)}&download=1`);
        dlBtn.setAttribute('download', item.name);
        row.appendChild(dlBtn);
      }
      list.appendChild(row);
    }
  }

  function playExplorerItem(item) {
    const url = `${apiBase}/api/stream?path=${encodeURIComponent(item.path)}`;
    loadSource(url, item.name, false, item.name, 0);
    closeDrawers();
    fetch(withToken(`${apiBase}/api/explorer/play`), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', ...authHeaders() },
      body: JSON.stringify({ path: item.path }),
    }).catch(() => {});
  }

  function findNeighborVideo(offset) {
    if (!state.explorerVideos.length) return null;
    const idx = state.explorerVideos.findIndex((i) => i.name === state.activeFile);
    if (idx < 0) return state.explorerVideos[0];
    const nextIdx = idx + offset;
    return (nextIdx >= 0 && nextIdx < state.explorerVideos.length) ? state.explorerVideos[nextIdx] : null;
  }

  function startAutoplayCountdown(nextItem) {
    cancelAutoplay();
    state.autoplayNextItem = nextItem;
    state.autoplayLeft = 5;
    el('autoplayNextName').textContent = nextItem.name;
    el('autoplayPlayNowBtn').textContent = `Play (${state.autoplayLeft}s)`;
    el('autoplayBanner').classList.add('visible');
    state.autoplayTimer = setInterval(() => {
      state.autoplayLeft--;
      if (state.autoplayLeft <= 0) {
        cancelAutoplay();
        playExplorerItem(nextItem);
      } else {
        el('autoplayPlayNowBtn').textContent = `Play (${state.autoplayLeft}s)`;
      }
    }, 1000);
  }

  function cancelAutoplay() {
    clearInterval(state.autoplayTimer);
    state.autoplayTimer = null;
    state.autoplayNextItem = null;
    el('autoplayBanner').classList.remove('visible');
  }

  /* Drawers */
  function openDrawer(which) {
    closeDrawers();
    el('drawerBackdrop').classList.add('open');
    if (which === 'settings') {
      state.settingsOpen = true;
      el('settingsDrawer').classList.add('open');
    } else if (which === 'explorer') {
      state.explorerOpen = true;
      el('explorerDrawer').classList.add('open');
      loadExplorer(state.explorerPath);
    }
  }

  function closeDrawers() {
    state.settingsOpen = false;
    state.explorerOpen = false;
    el('drawerBackdrop').classList.remove('open');
    el('settingsDrawer').classList.remove('open');
    el('explorerDrawer').classList.remove('open');
  }

  /* Build DSP UI */
  function renderDspUi() {
    const atmosGrid = el('atmosProfilesGrid');
    atmosGrid.innerHTML = '';
    Object.keys(window.VDM_ATMOS_PROFILES).forEach((profile) => {
      const b = document.createElement('button');
      b.className = 'opt-chip' + (state.atmosProfile === profile ? ' active' : '');
      b.textContent = profile;
      b.addEventListener('click', () => {
        state.atmosProfile = profile;
        dsp.setAtmos(state.atmosEnabled, state.atmosProfile);
        savePrefs();
        renderDspUi();
      });
      atmosGrid.appendChild(b);
    });
    const toggle = el('atmosToggleBtn');
    toggle.classList.toggle('on', state.atmosEnabled);
    toggle.setAttribute('aria-checked', String(state.atmosEnabled));

    const presetGrid = el('eqPresetsGrid');
    presetGrid.innerHTML = '';
    el('eqPresetLabel').textContent = state.dspBypassed ? 'Bypassed' : state.eqPreset;
    Object.keys(window.VDM_EQ_PRESETS).forEach((name) => {
      const b = document.createElement('button');
      b.className = 'opt-chip' + (state.eqPreset === name ? ' active' : '');
      b.textContent = name;
      b.addEventListener('click', () => {
        state.eqPreset = name;
        if (name !== 'Custom') {
          state.eqGains = window.VDM_EQ_PRESETS[name].slice();
          dsp.applyPreset(name);
        }
        savePrefs();
        renderDspUi();
      });
      presetGrid.appendChild(b);
    });

    const bandsContainer = el('eqBandsContainer');
    bandsContainer.innerHTML = '';
    const labels = ['60Hz', '230Hz', '910Hz', '3.6kHz', '14kHz'];
    labels.forEach((lbl, idx) => {
      const col = document.createElement('div');
      col.className = 'eq-band';
      const val = document.createElement('span');
      val.className = 'eq-val ltr';
      val.textContent = `${state.eqGains[idx] > 0 ? '+' : ''}${state.eqGains[idx]}dB`;
      const wrap = document.createElement('div');
      wrap.className = 'eq-slider-wrap';
      const input = document.createElement('input');
      input.type = 'range';
      input.min = '-12';
      input.max = '12';
      input.step = '1';
      input.className = 'glass-slider';
      input.value = String(state.eqGains[idx]);
      input.addEventListener('input', () => {
        const v = Number(input.value);
        state.eqGains[idx] = v;
        state.eqPreset = 'Custom';
        val.textContent = `${v > 0 ? '+' : ''}${v}dB`;
        el('eqPresetLabel').textContent = state.dspBypassed ? 'Bypassed' : 'Custom';
        dsp.setEqBand(idx, v);
        savePrefs();
      });
      wrap.appendChild(input);
      const freq = document.createElement('span');
      freq.className = 'eq-freq ltr';
      freq.textContent = lbl;
      col.append(val, wrap, freq);
      bandsContainer.appendChild(col);
    });
  }

  function renderSpeedChips() {
    const grid = el('speedGrid');
    grid.innerHTML = '';
    SPEED_OPTIONS.forEach((spd) => {
      const b = document.createElement('button');
      b.className = 'opt-chip ltr' + (Math.abs(state.speed - spd) < 0.01 ? ' active' : '');
      b.textContent = `${spd}x`;
      b.addEventListener('click', () => applySpeed(spd));
      grid.appendChild(b);
    });
  }

  /* Unified Pointer Events Gestures */
  let pointerState = null;
  let lastTapTime = 0;
  let singleTapTimer = null;

  gestureLayer.addEventListener('pointerdown', (e) => {
    if (state.settingsOpen || state.explorerOpen) return;
    gestureLayer.setPointerCapture(e.pointerId);
    const startX = e.clientX;
    const startY = e.clientY;
    const isRight = startX >= window.innerWidth * 0.5;
    pointerState = {
      id: e.pointerId,
      startX,
      startY,
      lastY: startY,
      mode: 'pending',
      isRight,
      startVal: isRight ? state.volume : state.brightness,
      longPressTriggered: false,
      savedSpeed: state.speed,
      longPressTimer: setTimeout(() => {
        if (pointerState && pointerState.mode === 'pending') {
          pointerState.longPressTriggered = true;
          pointerState.mode = 'speed2x';
          video.playbackRate = 2.0;
          showHud('2.0x Boost');
        }
      }, 420),
    };
  });

  gestureLayer.addEventListener('pointermove', (e) => {
    if (!pointerState || pointerState.id !== e.pointerId) return;
    const dy = pointerState.startY - e.clientY;
    const dx = Math.abs(e.clientX - pointerState.startX);
    if (pointerState.mode === 'pending' && (Math.abs(dy) > 16 || dx > 16)) {
      clearTimeout(pointerState.longPressTimer);
      if (Math.abs(dy) > dx) {
        pointerState.mode = pointerState.isRight ? 'volume' : 'brightness';
      } else {
        pointerState.mode = 'ignore';
      }
    }
    if (pointerState.mode === 'volume') {
      const nextVol = pointerState.startVal + (dy / 1.8);
      ensureDsp();
      applyVolume(nextVol, false);
      showHud(`Volume ${state.volume}%`);
    } else if (pointerState.mode === 'brightness') {
      const nextBright = pointerState.startVal + (dy / 2.2);
      applyBrightness(nextBright);
      showHud(`Brightness ${state.brightness}%`);
    }
  });

  function finishPointer(e) {
    if (!pointerState || pointerState.id !== e.pointerId) return;
    clearTimeout(pointerState.longPressTimer);
    const ps = pointerState;
    pointerState = null;

    if (ps.longPressTriggered) {
      video.playbackRate = ps.savedSpeed;
      showHud(`${ps.savedSpeed}x`);
      return;
    }

    if (ps.mode === 'pending') {
      const now = Date.now();
      if (now - lastTapTime < 260) {
        clearTimeout(singleTapTimer);
        lastTapTime = 0;
        seekBy(ps.isRight ? 10 : -10);
      } else {
        lastTapTime = now;
        singleTapTimer = setTimeout(() => {
          toggleControls();
          lastTapTime = 0;
        }, 230);
      }
    }
  }

  gestureLayer.addEventListener('pointerup', finishPointer);
  gestureLayer.addEventListener('pointercancel', finishPointer);

  /* Unmodified VDM.html Seek Bar Integration (zero edits to VDM.html) */
  const VDM_BAR_VW = 962;
  const VDM_BAR_VH = 148;
  const VDM_BAR_THUMB_MIN_X = 70;  // PAD_L (48) + THUMB_R (22)
  const VDM_BAR_THUMB_MAX_X = 892; // VW (962) - PAD_R (48) - THUMB_R (22)
  let vdmBarReady = false;
  let vdmRafId = null;

  function pushVdmBarProgress(pct, active) {
    if (!vdmSeekFrame || !vdmBarReady) return;
    try {
      const fn = vdmSeekFrame.contentWindow && vdmSeekFrame.contentWindow.setDownloadProgress;
      if (typeof fn === 'function') {
        fn(Math.max(0, Math.min(100, pct)), Boolean(active));
      }
    } catch (_) {}
  }

  function syncVdmBarFromVideo() {
    const dur = Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 0;
    const cur = video.currentTime || 0;
    const pct = dur > 0 ? (cur / dur) * 100 : 0;
    const active = !video.paused && !video.ended && dur > 0;
    pushVdmBarProgress(pct, active);
  }

  function startVdmRaf() {
    if (vdmRafId !== null || video.paused || video.ended) return;
    const tick = () => {
      vdmRafId = null;
      if (video.paused || video.ended || state.isClosing) return;
      if (!state.scrubbing) syncVdmBarFromVideo();
      vdmRafId = requestAnimationFrame(tick);
    };
    vdmRafId = requestAnimationFrame(tick);
  }

  function stopVdmRaf() {
    if (vdmRafId !== null) {
      cancelAnimationFrame(vdmRafId);
      vdmRafId = null;
    }
  }

  function vdmSeekFractionFromClientX(clientX, targetEl) {
    const rect = targetEl.getBoundingClientRect();
    const w = Math.max(1, rect.width);
    const h = Math.max(1, rect.height);
    // Account for canvas object-fit: contain letterboxing inside iframe
    const canvasAspect = VDM_BAR_VW / VDM_BAR_VH;
    let drawW = w;
    let offsetX = 0;
    if (w / h > canvasAspect) {
      drawW = h * canvasAspect;
      offsetX = (w - drawW) * 0.5;
    }
    const minPx = rect.left + offsetX + (VDM_BAR_THUMB_MIN_X / VDM_BAR_VW) * drawW;
    const maxPx = rect.left + offsetX + (VDM_BAR_THUMB_MAX_X / VDM_BAR_VW) * drawW;
    return Math.max(0, Math.min(1, (clientX - minPx) / Math.max(1, maxPx - minPx)));
  }

  function showSeekTooltip(frac) {
    if (!seekTooltip) return;
    const dur = Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 0;
    seekTooltip.style.left = `${(frac * 100).toFixed(2)}%`;
    seekTooltip.textContent = formatTime(frac * dur);
  }

  function setupVdmSeekFrame() {
    if (!vdmSeekFrame) return;
    try {
      const doc = vdmSeekFrame.contentDocument;
      if (!doc || !doc.head) return;
      if (!doc.getElementById('vdm-host-embed-style')) {
        const style = doc.createElement('style');
        style.id = 'vdm-host-embed-style';
        style.textContent = [
          'html, body {',
          '  background: #040303 !important;',
          '  margin: 0 !important;',
          '  padding: 0 !important;',
          '  gap: 0 !important;',
          '  width: 100% !important;',
          '  height: 100% !important;',
          '  min-height: 100% !important;',
          '  overflow: hidden !important;',
          '  display: flex !important;',
          '  align-items: center !important;',
          '  justify-content: center !important;',
          '}',
          '.test-bar { display: none !important; }',
          '.player-frame {',
          '  width: 100% !important;',
          '  height: 100% !important;',
          '  max-width: 100% !important;',
          '  border-radius: 0 !important;',
          '  padding: 0 !important;',
          '  background: #040303 !important;',
          '  display: flex !important;',
          '  align-items: center !important;',
          '  justify-content: center !important;',
          '}',
          '#barCanvas {',
          '  width: 100% !important;',
          '  height: 100% !important;',
          '  object-fit: contain !important;',
          '  display: block !important;',
          '}',
        ].join('\n');
        doc.head.appendChild(style);
      }

      const stage = doc.getElementById('stage') || doc.body;
      if (stage && !stage.dataset.vdmSeekBound) {
        stage.dataset.vdmSeekBound = '1';
        let draggingBar = false;

        stage.addEventListener('pointerdown', (e) => {
          draggingBar = true;
          state.scrubbing = true;
          if (seekWrap) seekWrap.classList.add('scrubbing');
          try { stage.setPointerCapture(e.pointerId); } catch (_) {}
          const frac = vdmSeekFractionFromClientX(e.clientX, stage);
          showSeekTooltip(frac);
          pushVdmBarProgress(frac * 100, !video.paused && !video.ended);
        });

        stage.addEventListener('pointermove', (e) => {
          const frac = vdmSeekFractionFromClientX(e.clientX, stage);
          showSeekTooltip(frac);
          if (draggingBar) {
            pushVdmBarProgress(frac * 100, !video.paused && !video.ended);
          }
        });

        const finishBarSeek = (e) => {
          if (!draggingBar) return;
          draggingBar = false;
          state.scrubbing = false;
          if (seekWrap) seekWrap.classList.remove('scrubbing');
          const frac = vdmSeekFractionFromClientX(e.clientX, stage);
          if (Number.isFinite(video.duration) && video.duration > 0) {
            video.currentTime = frac * video.duration;
            pushSyncPosition(true);
          }
          pushVdmBarProgress(frac * 100, !video.paused && !video.ended);
        };

        stage.addEventListener('pointerup', finishBarSeek);
        stage.addEventListener('pointercancel', finishBarSeek);
        stage.addEventListener('keydown', (e) => {
          if (e.key === 'ArrowLeft') seekBy(-5);
          else if (e.key === 'ArrowRight') seekBy(5);
        });
      }

      vdmBarReady = true;
      syncVdmBarFromVideo();
    } catch (_) {}
  }

  if (vdmSeekFrame) {
    vdmSeekFrame.addEventListener('load', setupVdmSeekFrame);
    if (!isServerMode) {
      vdmSeekFrame.src = '../vdm_progress_bar/VDM.html';
    }
    try {
      if (vdmSeekFrame.contentDocument && vdmSeekFrame.contentDocument.readyState === 'complete') {
        setupVdmSeekFrame();
      }
    } catch (_) {}
  }

  /* Video Events */
  video.addEventListener('play', () => {
    hideStatus();
    el('playIcon').style.display = 'none';
    el('pauseIcon').style.display = 'block';
    ensureDsp();
    syncVdmBarFromVideo();
    startVdmRaf();
  });

  video.addEventListener('pause', () => {
    el('playIcon').style.display = 'block';
    el('pauseIcon').style.display = 'none';
    stopVdmRaf();
    syncVdmBarFromVideo();
    pushSyncPosition(true);
  });

  video.addEventListener('waiting', () => {
    if (state.activeStreamUrl && !state.lastPlaybackError) {
      showStatus('Buffering…', true, false);
    }
  });

  video.addEventListener('playing', () => {
    state.lastPlaybackError = null;
    hideStatus();
    syncVdmBarFromVideo();
    startVdmRaf();
  });

  video.addEventListener('seeking', () => {
    if (!state.scrubbing) syncVdmBarFromVideo();
  });

  video.addEventListener('seeked', () => {
    if (!state.scrubbing) syncVdmBarFromVideo();
  });

  video.addEventListener('error', () => {
    stopVdmRaf();
    const msg = describeMediaError(video.error);
    state.lastPlaybackError = msg;
    showStatus(msg, false, true);
  });

  video.addEventListener('timeupdate', () => {
    const cur = video.currentTime || 0;
    const dur = Number.isFinite(video.duration) ? video.duration : 0;
    el('currentTimeLabel').textContent = formatTime(cur);
    el('durationLabel').textContent = formatTime(dur);
    if (!state.scrubbing && dur > 0) {
      syncVdmBarFromVideo();
    }
    updateActiveSubtitle();
    pushSyncPosition(false);
  });

  video.addEventListener('ended', () => {
    stopVdmRaf();
    pushVdmBarProgress(100, false);
    const next = findNeighborVideo(1);
    if (next) startAutoplayCountdown(next);
  });

  /* Wire Buttons */
  el('playPauseBtn').addEventListener('click', togglePlayPause);
  el('rewindBtn').addEventListener('click', () => seekBy(-10));
  el('forwardBtn').addEventListener('click', () => seekBy(10));
  el('screenshotBtn').addEventListener('click', captureScreenshotPng);
  el('aspectBtn').addEventListener('click', () => {
    state.aspectIdx = (state.aspectIdx + 1) % ASPECT_MODES.length;
    applyAspect();
    savePrefs();
  });
  el('speedBtn').addEventListener('click', () => {
    const idx = SPEED_OPTIONS.findIndex((s) => Math.abs(s - state.speed) < 0.01);
    applySpeed(SPEED_OPTIONS[(idx + 1) % SPEED_OPTIONS.length]);
  });
  el('muteBtn').addEventListener('click', () => applyVolume(state.volume, !state.muted));
  el('volumeSlider').addEventListener('input', (e) => {
    ensureDsp();
    applyVolume(Number(e.target.value), false);
  });
  el('fullscreenBtn').addEventListener('click', () => {
    if (!document.fullscreenElement) {
      document.documentElement.requestFullscreen?.().catch(() => {});
    } else {
      document.exitFullscreen?.().catch(() => {});
    }
  });
  el('settingsBtn').addEventListener('click', () => openDrawer('settings'));
  el('explorerBtn').addEventListener('click', () => openDrawer('explorer'));
  openExplorerEmptyBtn.addEventListener('click', () => openDrawer('explorer'));
  el('closeSettingsBtn').addEventListener('click', closeDrawers);
  el('closeExplorerBtn').addEventListener('click', closeDrawers);
  el('drawerBackdrop').addEventListener('click', closeDrawers);
  el('ccBtn').addEventListener('click', () => el('subtitleFileInput').click());
  el('loadSubFileBtn').addEventListener('click', () => el('subtitleFileInput').click());
  el('clearSubBtn').addEventListener('click', () => {
    state.subCues = [];
    clearSubtitleTrack();
    subtitleCue.textContent = '';
  });
  el('subOffsetMinusBtn').addEventListener('click', () => { state.subOffsetSec -= 0.5; applySubtitleStyle(); pushSyncPosition(true); });
  el('subOffsetPlusBtn').addEventListener('click', () => { state.subOffsetSec += 0.5; applySubtitleStyle(); pushSyncPosition(true); });
  el('subSizeSlider').addEventListener('input', (e) => { state.subSizePx = Number(e.target.value); applySubtitleStyle(); savePrefs(); });
  el('subBgSlider').addEventListener('input', (e) => { state.subBgOpacity = Number(e.target.value) / 100; applySubtitleStyle(); savePrefs(); });

  el('subtitleFileInput').addEventListener('change', (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    file.arrayBuffer().then((buf) => {
      loadSubtitleText(decodeSubtitleBytes(buf));
      showHud(`Subtitles loaded (${state.subCues.length} cues)`);
    }).catch(() => {
      showHud('Could not read subtitle file');
    });
    e.target.value = '';
  });

  el('atmosToggleBtn').addEventListener('click', () => {
    state.atmosEnabled = !state.atmosEnabled;
    dsp.setAtmos(state.atmosEnabled, state.atmosProfile);
    savePrefs();
    renderDspUi();
  });

  el('expUpBtn').addEventListener('click', () => loadExplorer(state.explorerParent || ''));
  el('expRefreshBtn').addEventListener('click', () => loadExplorer(state.explorerPath));
  el('expSearchInput').addEventListener('input', renderExplorerList);
  el('expPrevBtn').addEventListener('click', () => { const p = findNeighborVideo(-1); if (p) playExplorerItem(p); });
  el('expNextBtn').addEventListener('click', () => { const n = findNeighborVideo(1); if (n) playExplorerItem(n); });
  el('autoplayCancelBtn').addEventListener('click', cancelAutoplay);
  el('autoplayPlayNowBtn').addEventListener('click', () => { if (state.autoplayNextItem) playExplorerItem(state.autoplayNextItem); });

  el('openLocalVideoBtn').addEventListener('click', () => el('localVideoInput').click());
  el('localVideoInput').addEventListener('change', (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    revokeActiveObjectUrl();
    activeObjectUrl = URL.createObjectURL(file);
    loadSource(activeObjectUrl, file.name, false, file.name, 0, true);
    closeDrawers();
    e.target.value = '';
  });

  document.addEventListener('visibilitychange', () => {
    if (document.hidden) {
      stopVdmRaf();
      clearTimeout(statusPollTimer);
      abortPendingRequest(statusAbortController);
    } else if (!state.isClosing) {
      if (isServerMode) fetchServerStatus();
      syncVdmBarFromVideo();
      startVdmRaf();
    }
  });

  window.addEventListener('pagehide', () => {
    state.isClosing = true;
    stopVdmRaf();
    clearTimeout(statusPollTimer);
    clearTimeout(singleTapTimer);
    clearTimeout(state.hudTimer);
    cancelAutoplay();
    abortPendingRequest(statusAbortController);
    abortPendingRequest(explorerAbortController);
    abortPendingRequest(subtitleAbortController);
    removePendingMetaHandler();
    clearSubtitleTrack();
    revokeActiveObjectUrl();
    destroyHls();
  });

  /* Init */
  loadPrefs();
  applyAspect();
  applyVolume(state.volume, false);
  applySubtitleStyle();
  renderSpeedChips();
  renderDspUi();

  if (!isServerMode) {
    el('localTestCard').style.display = 'flex';
    el('mediaStatusMeta').textContent = 'Local Test Mode';
    showStatus('Local Test Mode — open a video file from Settings', false, false);
  } else {
    fetchServerStatus();
  }
})();
