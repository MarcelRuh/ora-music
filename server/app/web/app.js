'use strict';
/* ORA-Music-Weboberfläche: Bibliothek, Web-Player, Ordner, Server-Lautsprecher und Verwaltung.
   Kein innerHTML mit Daten – alles wird über den DOM-Builder h() erzeugt. */
(() => {
  const $ = (sel, root = document) => root.querySelector(sel);
  const SVG = 'http://www.w3.org/2000/svg';
  const view = $('#view');
  let audio = $('#audio');
  const seek = $('#seek');
  const volume = $('#volume');
  const targetSelect = $('#target');
  const toggleBtn = $('#btn-toggle');
  let isAdmin = false;
  let STORE_KEY = 'ora.player';
  const NORMALIZE_KEY = 'ora.normalize';
  const BITRATE_KEY = 'ora.bitrate';
  const BITRATES = [0, 96, 128, 192];
  let browserBitrate = 0;
  try {
    const saved = Number(localStorage.getItem(BITRATE_KEY));
    if (BITRATES.includes(saved)) browserBitrate = saved;
  } catch { /* privater Modus */ }
  let normalizeBrowser = (() => { try { return localStorage.getItem(NORMALIZE_KEY) !== '0'; } catch { return true; } })();

  /* ---------- Hilfen ---------- */

  class ApiError extends Error {
    constructor(detail, code, status) { super(detail); this.code = code; this.status = status; }
  }

  let sessionEpoch = 0;
  async function api(path, { method = 'GET', body } = {}) {
    const epoch = sessionEpoch;
    const headers = { Accept: 'application/json' };
    if (currentUser) headers['X-Ora-User'] = encodeURIComponent(currentUser);
    if (method !== 'GET' && method !== 'HEAD') headers['X-Ora-Web'] = '1';
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    let res;
    try {
      res = await fetch(path, {
        method, headers, credentials: 'same-origin', cache: 'no-store',
        body: body === undefined ? undefined : JSON.stringify(body),
      });
    } catch {
      throw new ApiError('Der Server ist gerade nicht erreichbar.', 'NETWORK', 0);
    }
    if (epoch !== sessionEpoch) throw new ApiError('Sitzung beendet.', 'UNAUTHORIZED', 401);
    if (res.status === 204) return null;
    let data = null;
    try { data = await res.json(); } catch { /* keine JSON-Antwort */ }
    if (epoch !== sessionEpoch) throw new ApiError('Sitzung beendet.', 'UNAUTHORIZED', 401);
    if (!res.ok) {
      const err = new ApiError((data && data.detail) || `Unerwartete Antwort (${res.status}).`,
        (data && data.code) || `HTTP_${res.status}`, res.status);
      if (res.status === 401 && path !== '/api/auth/session') showLogin();
      throw err;
    }
    return data;
  }

  function h(tag, props, ...kids) {
    const el = document.createElement(tag);
    for (const [key, value] of Object.entries(props || {})) {
      if (value == null || value === false) continue;
      if (key === 'class') el.className = value;
      else if (key === 'text') el.textContent = value;
      else if (key === 'value') el.value = value;
      else if (key.startsWith('on') && typeof value === 'function') el.addEventListener(key.slice(2), value);
      else el.setAttribute(key, value === true ? '' : String(value));
    }
    append(el, kids);
    return el;
  }

  function append(el, kids) {
    for (const kid of kids.flat(Infinity)) {
      if (kid == null || kid === false) continue;
      el.append(kid instanceof Node ? kid : document.createTextNode(String(kid)));
    }
    return el;
  }

  function icon(name) {
    const svg = document.createElementNS(SVG, 'svg');
    svg.setAttribute('aria-hidden', 'true');
    svg.setAttribute('focusable', 'false');
    const use = document.createElementNS(SVG, 'use');
    use.setAttribute('href', '#i-' + name);
    svg.append(use);
    return svg;
  }

  function cover(url, seed = '') {
    // Ersatzmotiv ohne Netzabruf. Dasselbe Album behält die Farbe seiner Platte.
    const blank = () => {
      let tone = 0;
      for (const ch of seed || '') tone = (tone * 31 + ch.codePointAt(0)) % 5;
      return h('div', { class: 'cover-blank', 'data-tone': tone, 'aria-hidden': 'true' }, h('div', { class: 'vinyl' }));
    };
    if (!url) return blank();
    const img = h('img', { class: 'cover', src: url, alt: '', loading: 'lazy', decoding: 'async' });
    img.addEventListener('error', () => img.replaceWith(blank()), { once: true });
    return img;
  }

  function fmt(ms) {
    const total = Math.max(0, Math.floor((ms || 0) / 1000));
    const hours = Math.floor(total / 3600);
    const min = Math.floor((total % 3600) / 60);
    const sec = String(total % 60).padStart(2, '0');
    return hours ? `${hours}:${String(min).padStart(2, '0')}:${sec}` : `${min}:${sec}`;
  }

  function fmtLong(ms) {
    if (ms > 0 && ms < 60000) return fmt(ms);
    const minutes = Math.round((ms || 0) / 60000);
    if (minutes < 60) return `${minutes} min`;
    return `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
  }

  const dateFormat = new Intl.DateTimeFormat('de-DE', { dateStyle: 'medium', timeStyle: 'short' });
  function fmtDate(iso) {
    if (!iso) return '–';
    const date = new Date(iso);
    return Number.isNaN(date.getTime()) ? '–' : dateFormat.format(date);
  }

  const plural = (n, one, many) => `${n.toLocaleString('de-DE')} ${n === 1 ? one : many}`;
  const fold = (s) => (s || '').normalize('NFKD').replace(/[̀-ͯ]/g, '').toLocaleLowerCase('de-DE');

  let toastTimer;
  function toast(message, error = false) {
    const box = $('#toast');
    box.textContent = message;
    box.classList.toggle('error', error);
    box.classList.toggle('solo', $('#shell').hidden);
    box.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => box.classList.remove('show'), error ? 6000 : 3500);
  }

  const fail = (err) => { if (!(err instanceof ApiError && err.status === 401)) toast(err.message || String(err), true); };

  function setFill(range) {
    const max = Number(range.max) || 0;
    const pct = max > 0 ? (Number(range.value) / max) * 100 : 0;
    range.style.setProperty('--fill', `${pct}%`);
  }

  function shuffle(list) {
    const copy = list.slice();
    for (let i = copy.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      [copy[i], copy[j]] = [copy[j], copy[i]];
    }
    return copy;
  }

  /* Zufallsreihenfolge im Browser: order[i] = Index in der ursprünglichen Liste */
  function shuffledOrder(n, start) {
    const rest = shuffle([...Array(n).keys()].filter((i) => i !== start));
    return start >= 0 && start < n ? [start, ...rest] : rest;
  }
  function validOrder(order, n) {
    if (!Array.isArray(order) || order.length !== n) return false;
    return new Set(order).size === n && order.every((v) => Number.isInteger(v) && v >= 0 && v < n);
  }
  function orderInsert(order, at, count, total) {
    if (!order) return null;
    const added = Array.from({ length: count }, (_, k) => total + k);
    return [...order.slice(0, at), ...added, ...order.slice(at)];
  }
  function orderRemove(order, i) {
    if (!order) return null;
    const removed = order[i];
    return order.filter((_, k) => k !== i).map((v) => (v > removed ? v - 1 : v));
  }

  /* ---------- Titel-Zwischenspeicher ---------- */

  const cache = new Map();
  const stale = new Set();
  const remember = (list) => {
    for (const t of list || []) {
      if (!t || !t.id) continue;
      cache.set(t.id, t);
      stale.delete(t.id);
    }
    return list;
  };

  async function ensureTracks(ids) {
    const wanted = [...new Set(ids)].filter((id) => !cache.has(id) || stale.has(id));
    const gone = new Set(wanted);
    const valid = wanted.filter((id) => /^t_[0-9a-f]{64}$/.test(id));
    for (let i = 0; i < valid.length; i += 500) {
      const track_ids = valid.slice(i, i + 500);
      const data = await api('/api/tracks/resolve', { method: 'POST', body: { track_ids } });
      if (!Array.isArray(data?.items) || data.items.some((t) => !t || !gone.has(t.id) || !t.stream_url)) {
        throw new Error('Die Titelliste konnte nicht geladen werden.');
      }
      for (const t of remember(data.items)) gone.delete(t.id);
    }
    for (const id of gone) { cache.delete(id); stale.delete(id); }
    return gone;
  }


  /* ---------- Player ---------- */

  const P = {
    target: 'browser',
    queue: [],
    index: -1,
    position: 0,      // gemerkte Position, solange im Browser noch nichts geladen ist
    volume: 80,
    server: null,     // letzter PlayerState vom Server
    serverAt: 0,      // Zeitpunkt des letzten PlayerState
    serverAvailable: false,
    serverReason: null,
    dragging: false,
    pendingSeek: null,
    sourceTrack: null,  // Metadaten der geladenen Quelle bleiben auch während eines neuen Scans erhalten.
    shuffle: false,
    repeat: 'off',    // 'off' | 'all' | 'one'
    order: null,      // Browser: ursprüngliche Reihenfolge der gemischten Warteschlange
  };

  const REPEAT_MODES = ['off', 'all', 'one'];

  let lastSaved = null;
  function save(volume = P.volume) {
    try {
      const state = JSON.stringify({
        target: P.target, queue: P.queue, index: P.index, volume,
        shuffle: P.shuffle, repeat: P.repeat, order: P.order,
        position: P.target === 'browser' ? Math.round(browserPosition()) : 0,
      });
      localStorage.setItem(STORE_KEY, state);
      lastSaved = state;
    } catch { /* privater Modus oder voll */ }
  }

  // Ein älterer Tab darf beim automatischen Speichern keine neuere Liste überschreiben.
  function savePosition() {
    if (isServer() || !hasSource()) return;
    try {
      const stored = localStorage.getItem(STORE_KEY);
      if (stored === lastSaved) return save(JSON.parse(stored || '{}').volume);
      if (!stored || !lastSaved) return;
      // Eine reine Lautstärkeänderung im anderen Tab lässt den Abspielstand gültig.
      const { volume } = JSON.parse(stored);
      if (JSON.stringify({ ...JSON.parse(lastSaved), volume }) === stored) save(volume);
    } catch { /* privater Modus */ }
  }

  function restore() {
    try {
      lastSaved = localStorage.getItem(STORE_KEY);
      const saved = JSON.parse(lastSaved || '{}');
      if (Array.isArray(saved.queue)) P.queue = saved.queue.filter((id) => typeof id === 'string');
      if (Number.isInteger(saved.index)) P.index = saved.index;
      if (Number.isFinite(saved.position)) P.position = saved.position;
      if (Number.isFinite(saved.volume)) P.volume = Math.min(100, Math.max(0, saved.volume));
      if (saved.target === 'server') P.target = 'server';
      if (typeof saved.shuffle === 'boolean') P.shuffle = saved.shuffle;
      if (REPEAT_MODES.includes(saved.repeat)) P.repeat = saved.repeat;
      P.order = validOrder(saved.order, P.queue.length) ? saved.order : null;
    } catch { /* ignorieren */ }
    if (P.index >= P.queue.length) P.index = P.queue.length - 1;
    if (P.queue.length && P.index < 0) P.index = 0;
  }

  const isServer = () => P.target === 'server';
  const hasSource = () => Boolean(audio.getAttribute('src'));
  const browserPosition = () => P.pendingSeek ?? (hasSource() ? audio.currentTime * 1000 : P.position);

  function currentTrack() {
    if (isServer()) return P.server && P.server.track ? P.server.track : cache.get(P.queue[P.index]) || null;
    return cache.get(P.queue[P.index]) || P.sourceTrack;
  }

  function isPlaying() {
    if (isServer()) return Boolean(P.server && P.server.state === 'playing');
    return hasSource() && !audio.paused && !audio.ended;
  }

  function position() {
    if (isServer()) {
      if (!P.server) return 0;
      let pos = P.server.position_ms || 0;
      if (P.server.state === 'playing') pos += Date.now() - P.serverAt;
      return Math.min(pos, P.server.duration_ms || pos);
    }
    return browserPosition();
  }

  function duration() {
    if (isServer()) return (P.server && P.server.duration_ms) || 0;
    if (hasSource() && Number.isFinite(audio.duration)) return audio.duration * 1000;
    const track = currentTrack();
    return track ? track.duration_ms || 0 : 0;
  }

  // Einträge bleiben bei eigenen Änderungen wiedererkennbar, auch bei doppelten Titeln.
  let serverEntries = [];
  function setServer(state, entries) {
    if (!state) return;
    P.server = state;
    P.serverAt = Date.now();
    if (isServer()) {
      const replaced = state.queue !== P.queue && state.queue.join() !== P.queue.join();
      const changed = state.index !== P.index || replaced;
      if (entries) serverEntries = entries;
      else if (replaced || serverEntries.length !== state.queue.length) serverEntries = state.queue.map(() => ({}));
      P.queue = state.queue;
      P.index = state.queue.length ? state.index : -1;
      if (state.track) remember([state.track]);
      P.shuffle = Boolean(state.shuffle);
      P.repeat = REPEAT_MODES.includes(state.repeat) ? state.repeat : 'off';
      P.order = null;
      if (changed) queueChanged();
    }
    renderPlayer();
  }

  let loadSeq = 0;
  async function loadBrowser(index, startMs = 0, autoplay = true, { direction = 1, automatic = false, queue = P.queue, order = P.order } = {}) {
    const previousQueue = P.queue;
    if (!queue[index]) return;
    const seq = ++loadSeq;
    // Bei nicht erreichbaren Ordnern nur überspringen, nie aus der gespeicherten Liste löschen.
    let checked = 0;
    let track;
    while (checked < queue.length) {
      const positions = [];
      const count = checked ? PAGE : 1;
      while (positions.length < count && checked < queue.length) {
        const pos = index + direction * checked++;
        if (P.repeat !== 'all' && (pos < 0 || pos >= queue.length)) break;
        positions.push((pos + queue.length) % queue.length);
      }
      if (!positions.length) break;
      await ensureTracks(positions.map((i) => queue[i]));
      if (seq !== loadSeq || isServer()) return;
      if (P.queue !== previousQueue) {
        // Während der Anfrage wurde die Liste bearbeitet. Nur eindeutige Ziele weiterverfolgen.
        const id = queue[index];
        const target = P.queue.indexOf(id);
        if (queue === previousQueue && target >= 0 && target === P.queue.lastIndexOf(id)
            && queue.indexOf(id) === queue.lastIndexOf(id)) {
          return loadBrowser(target, startMs, autoplay, { direction, automatic });
        }
        toast('Die Warteschlange wurde geändert. Bitte wähle den Titel erneut.');
        return;
      }
      const found = positions.find((i) => cache.has(queue[i]));
      if (found !== undefined) {
        if (index !== found) {
          startMs = 0;
          toast('Nicht verfügbare Titel wurden übersprungen.');
        }
        index = found;
        track = cache.get(queue[index]);
        break;
      }
    }
    if (!track) {
      toast('Kein weiterer Titel verfügbar. Prüfe den Musikordner.', true);
      renderPlayer();
      return;
    }
    // Die bisherige Wiedergabe erst ersetzen, wenn der neue Titel gefunden wurde.
    P.queue = queue;
    P.order = order;
    P.index = index;
    P.position = startMs;
    P.pendingSeek = startMs > 0 ? startMs : null;
    const source = new URL(track.stream_url, location.origin);
    if (browserBitrate) source.searchParams.set('bitrate', browserBitrate);
    cancelTransition();
    P.sourceTrack = track;
    audio.src = source.href;
    applyVolume();
    audio.load();
    renderPlayer();
    queueChanged();
    if (automatic) savePosition(); else save();
    if (autoplay) {
      try { await audio.play(); } catch (err) {
        if (err?.name === 'NotAllowedError' && seq === loadSeq) toast('Der Browser hat die Wiedergabe blockiert. Drücke auf Abspielen.', true);
      }
    }
  }

  function stopBrowser() {
    cancelTransition();
    sleep(0);
    ++loadSeq;
    P.pendingSeek = null;
    P.sourceTrack = null;
    audio.pause();
    audio.removeAttribute('src');
    audio.load();
    P.position = 0;
    renderPlayer();
  }

  function serverQueueVersion() {
    // Bis zur ersten Statusabfrage kann die angezeigte Liste noch aus dem Browser stammen.
    if (!P.server?.queue_version || P.server.queue !== P.queue) {
      throw new Error('Die Warteschlange des Servers ist noch nicht geladen. Bitte versuche es gleich erneut.');
    }
    return P.server.queue_version;
  }

  /* keepOrder: Reihenfolge übernehmen, auch wenn Zufall an ist (Warteschlange bearbeiten) */
  async function serverPlay(ids, index, startMs, keepPaused, keepOrder = false, entries) {
    const state = await api('/api/player/play', { method: 'POST',
      body: { track_ids: ids, start_index: index, position_ms: Math.round(startMs), keep_order: keepOrder,
        allow_missing: true, start_paused: keepPaused,
        expected_queue_version: isServer() && (keepOrder || entries) ? serverQueueVersion() : undefined } });
    setServer(state, entries);
  }

  async function playQueue(ids, start = 0, startMs = 0) {
    if (!ids.length) return;
    try {
      if (isServer()) {
        await serverPlay(ids, start, startMs, false);
      } else if (P.shuffle && ids.length > 1) {
        const order = shuffledOrder(ids.length, start);
        await loadBrowser(0, startMs, true, { queue: order.map((i) => ids[i]), order });
      } else {
        await loadBrowser(start, startMs, true, { queue: ids.slice(), order: null });
      }
    } catch (err) { fail(err); }
  }

  /* Warteschlange ersetzen, ohne die laufende Wiedergabe zu unterbrechen (im Browser) bzw.
     mit kurzem Neuladen an derselben Stelle (Server-Lautsprecher hat keine Queue-Bearbeitung). */
  async function applyQueue(ids, index, { restart = false, order = null, entries } = {}) {
    if (!ids.length && isServer()) {
      const version = encodeURIComponent(serverQueueVersion());
      setServer(await api('/api/player/clear?expected_queue_version=' + version, { method: 'POST' }));
      return;
    }
    if (!ids.length) return clearQueue();
    if (isServer()) {
      const wasPlaying = isPlaying();
      await serverPlay(ids, index, restart ? 0 : position(), !wasPlaying, true, entries);
      return;
    }
    const wasPlaying = isPlaying();
    const reload = restart && hasSource();
    if (restart) stopBrowser();
    P.queue = ids;
    P.order = validOrder(order, ids.length) ? order : null;
    P.index = index;
    save();
    renderPlayer();
    queueChanged();
    if (reload) await loadBrowser(index, 0, wasPlaying);
  }

  let queueEdits = Promise.resolve();
  function editQueue(work, index, rows) {
    if (!isServer()) return rows ? undefined : work(index).catch(fail);
    queueEdits = queueEdits.then(async () => {
      if (!isServer()) return;
      serverQueueVersion();
      if (index === undefined) return work();
      const current = serverEntries.indexOf(rows?.[index]);
      if (current < 0) throw new Error('Die Warteschlange hat sich inzwischen geändert. Bitte wähle den Titel erneut.');
      return work(current);
    }).catch((err) => {
      fail(err);
      if (err.code === 'QUEUE_CHANGED') return poll();
    });
    return queueEdits;
  }

  function enqueue(ids, next = false) {
    if (!ids.length) return;
    return editQueue(async () => {
      if (!P.queue.length || P.index < 0) {
        if (isServer()) await serverPlay(ids, 0, 0, false, false, ids.map(() => ({})));
        else await playQueue(ids, 0);
        return;
      }
      const at = next ? P.index + 1 : P.queue.length;
      const queue = [...P.queue.slice(0, at), ...ids, ...P.queue.slice(at)];
      const entries = isServer() ? [...serverEntries.slice(0, at), ...ids.map(() => ({})), ...serverEntries.slice(at)] : null;
      await applyQueue(queue, P.index, { entries, order: orderInsert(P.order, at, ids.length, P.queue.length) });
      toast(next ? `${plural(ids.length, 'Titel', 'Titel')} als Nächstes eingereiht.` : `${plural(ids.length, 'Titel', 'Titel')} zur Warteschlange hinzugefügt.`);
    });
  }

  function moveInQueue(index, target) {
    const rows = isServer() ? serverEntries : null;
    return editQueue(async (from) => {
      const to = rows ? serverEntries.indexOf(rows[target]) : target;
      if (from === to || to < 0 || to >= P.queue.length) return;
      const positions = P.queue.map((_, i) => i);
      positions.splice(to, 0, positions.splice(from, 1)[0]);
      await applyQueue(positions.map((i) => P.queue[i]), positions.indexOf(P.index), {
        entries: rows && positions.map((i) => serverEntries[i]),
        order: P.order && positions.map((i) => P.order[i]),
      });
    }, index, rows);
  }

  function removeAt(index, rows) {
    return editQueue(async (i) => {
      const queue = P.queue.slice();
      queue.splice(i, 1);
      const current = i === P.index;
      const next = Math.min(P.index - (i < P.index ? 1 : 0), queue.length - 1);
      await applyQueue(queue, Math.max(0, next), {
        entries: rows && serverEntries.filter((_, n) => n !== i),
        restart: current, order: orderRemove(P.order, i),
      });
    }, index, rows);
  }

  async function playAt(i) {
    try {
      if (isServer()) await serverPlay(P.queue, i, 0, false, true);
      else await loadBrowser(i, 0, true);
    } catch (err) { fail(err); }
  }

  async function clearQueue() {
    try {
      if (isServer()) {
        setServer(await api('/api/player/stop', { method: 'POST' }));
        toast('Der Server-Lautsprecher ist gestoppt.');
        return;
      }
      stopBrowser();
      P.queue = [];
      P.index = -1;
      P.order = null;
      save();
      renderPlayer();
      queueChanged();
    } catch (err) { fail(err); }
  }

  async function toggle() {
    try {
      if (isServer()) { setServer(await api('/api/player/toggle', { method: 'POST' })); return; }
      if (!P.queue.length) { toast('Wähle zuerst einen Ordner oder Titel.'); return; }
      if (!hasSource() || audio.error) { await loadBrowser(Math.max(0, P.index), browserPosition(), true); return; }
      if (audio.paused) await audio.play(); else audio.pause();
    } catch (err) { fail(err); }
  }

  async function next({ automatic = false } = {}) {
    try {
      if (isServer()) { setServer(await api('/api/player/next', { method: 'POST' })); return; }
      if (P.index < P.queue.length - 1) await loadBrowser(P.index + 1, 0, true, { automatic });
      else if (P.repeat === 'all' && P.queue.length) await loadBrowser(0, 0, true, { automatic });
    } catch (err) { fail(err); }
  }

  async function previous() {
    try {
      if (isServer()) { setServer(await api('/api/player/previous', { method: 'POST' })); return; }
      if (!P.queue.length) return;
      const wrap = P.repeat === 'all' && P.queue.length > 1;
      if (browserPosition() > 3000 || (P.index <= 0 && !wrap)) {
        await seekTo(0);
      } else {
        await loadBrowser(P.index > 0 ? P.index - 1 : P.queue.length - 1, 0, true, { direction: -1 });
      }
    } catch (err) { fail(err); }
  }

  async function seekTo(ms) {
    try {
      if (isServer()) { setServer(await api('/api/player/seek', { method: 'POST', body: { position_ms: Math.round(ms) } })); return; }
      cancelTransition();
      if (hasSource() && audio.readyState === 0) P.pendingSeek = ms;
      else if (hasSource()) audio.currentTime = ms / 1000;
      else P.position = ms;
      save();
      renderPlayer();
    } catch (err) { fail(err); }
  }

  let volumeTimer;
  function changeVolume(value) {
    if (isServer()) {
      clearTimeout(volumeTimer);
      volumeTimer = setTimeout(() => {
        api('/api/player/volume', { method: 'POST', body: { volume: value } }).then(setServer, fail);
      }, 150);
      return;
    }
    P.volume = value;
    applyVolume();
    try {
      const stored = localStorage.getItem(STORE_KEY);
      if (stored && stored !== lastSaved) {
        localStorage.setItem(STORE_KEY, JSON.stringify({ ...JSON.parse(stored), volume: value }));
        return;
      }
    } catch { /* privater Modus */ }
    save();
  }

  /* Lautstärke im Browser: gemessene Lautheit (gain_db) nur absenken – nie über 100 % */
  function applyVolume() {
    function level(track) {
      const gain = normalizeBrowser && track && typeof track.gain_db === 'number' ? Math.min(0, track.gain_db) : 0;
      return Math.max(0, Math.min(1, (P.volume / 100) * sleepGain * 10 ** (gain / 20)));
    }
    const ratio = standby?.ratio || 0;
    audio.volume = level(currentTrack()) * (1 - ratio);
    if (standby?.media) standby.media.volume = level(standby.track) * ratio;
  }

  async function switchTarget(target) {
    if (target === P.target) return;
    if (target === 'server' && !P.serverAvailable) {
      toast(P.serverReason || 'Der Server-Lautsprecher ist nicht verfügbar.', true);
      targetSelect.value = P.target;
      return;
    }
    targetSelect.disabled = true;
    try {
      if (target === 'server') {
        const ids = P.queue.slice();
        const index = P.index;
        const pos = browserPosition();
        const wasPlaying = isPlaying();
        audio.pause();
        await api('/api/player/mode', { method: 'POST', body: { shuffle: P.shuffle, repeat: P.repeat } }).catch(() => {});
        if (ids.length && index >= 0) {
          await serverPlay(ids, index, pos, !wasPlaying, true).catch((err) => {
            if (wasPlaying) audio.play().catch(() => {});
            throw err;
          });
        }
        P.target = 'server';
        stopBrowser();
        setServer(P.server && ids.length ? P.server : await api('/api/player'));
        // Bei identischem Inhalt und Index ändern sich trotzdem Ziel und Zeilenaktionen.
        queueChanged();
        toast('Wiedergabe läuft jetzt über den Server-Lautsprecher.');
      } else {
        const state = await api('/api/player');
        const playing = state.state === 'playing';
        if (state.state !== 'stopped') await api('/api/player/stop', { method: 'POST' });
        P.target = 'browser';
        P.queue = state.queue.slice();
        P.index = state.queue.length ? state.index : -1;
        P.shuffle = Boolean(state.shuffle);
        P.repeat = REPEAT_MODES.includes(state.repeat) ? state.repeat : 'off';
        P.order = null;
        if (P.queue.length && state.state !== 'stopped') await loadBrowser(P.index, state.position_ms, playing);
        else { P.position = 0; renderPlayer(); queueChanged(); }
        toast('Wiedergabe läuft jetzt in diesem Browser.');
      }
    } catch (err) {
      fail(err);
    } finally {
      targetSelect.disabled = false;
      targetSelect.value = P.target;
      save();
      schedulePoll();
      renderPlayer();
    }
  }

  /* Server-Zustand abfragen, solange der Server-Lautsprecher gewählt ist */
  let pollTimer = null;
  let polling = false;
  async function poll() {
    if (!isServer() || polling || document.hidden || $('#shell').hidden) return;
    polling = true;
    const before = P.server;
    const known = before?.queue === P.queue && before.queue_version;
    try {
      const state = await api('/api/player' + (known ? '?known_queue=' + encodeURIComponent(known) : ''));
      if (!isServer() || before !== P.server || $('#shell').hidden) return;
      if (!state.queue && known && state.queue_version === known) state.queue = P.queue;
      if (Array.isArray(state.queue)) setServer(state);
    } catch { /* nächster Versuch */ } finally { polling = false; }
  }
  function schedulePoll() {
    clearInterval(pollTimer);
    pollTimer = null;
    if (isServer()) { poll(); pollTimer = setInterval(poll, 1000); }
  }

  /* ---------- Player-Leiste ---------- */

  let lastMetadata;
  let lastPlaying = null;
  function renderPlayer() {
    if ($('#shell').hidden) return;
    const track = currentTrack();
    const playing = isPlaying();
    const unavailable = !track && !isServer() && P.index >= 0 && Boolean(P.queue[P.index]);
    const metadata = track ? JSON.stringify([track.id, track.title, track.artist, track.album, track.cover_url]) : unavailable;
    if (metadata !== lastMetadata) {
      lastMetadata = metadata;
      $('#now-title').textContent = track ? track.title : unavailable ? 'Titel nicht verfügbar' : 'Bereit';
      $('#now-artist').textContent = track ? track.artist || track.album || '' : unavailable ? 'Zum erneuten Laden auf Abspielen drücken' : 'Titel auswählen';
      $('#now-artist').title = track && track.album ? `Album: ${track.album}` : '';
      const art = $('#now-cover');
      art.disabled = !track;
      art.replaceChildren(track ? cover(track.cover_url, track.album_id || track.id) : icon('note'));
      tint(art);
      if (dialog.open && $('#track-detail')) {
        if (track) renderDetail(track);
        else closeDialog();
      }
      document.title = track ? `${track.title} – ${track.artist} | ORA Music` : 'ORA Music';
      updateMediaSession(track);
      markPlaying();
    }
    if (playing !== lastPlaying) {
      lastPlaying = playing;
      if ($('#full-toggle')) {
        $('#full-toggle').replaceChildren(icon(playing ? 'pause' : 'play'));
        $('#full-toggle').setAttribute('aria-label', playing ? 'Pausieren' : 'Abspielen');
      }
      $('.player').classList.toggle('is-playing', playing);
      toggleBtn.replaceChildren(icon(playing ? 'pause' : 'play'));
      toggleBtn.setAttribute('aria-label', playing ? 'Pausieren' : 'Abspielen');
    }
    const dur = duration();
    const pos = Math.min(position(), dur || Infinity);
    seek.max = String(Math.max(0, Math.round(dur)));
    seek.disabled = !track || !dur;
    if (!P.dragging) {
      seek.value = String(Math.round(pos));
      $('#time-pos').textContent = fmt(pos);
      seek.setAttribute('aria-valuetext', `${fmt(pos)} von ${fmt(dur)}`);
    }
    $('#time-dur').textContent = fmt(dur);
    setFill(seek);
    const vol = isServer() ? (P.server ? P.server.volume : 0) : P.volume;
    if (document.activeElement !== volume) volume.value = String(vol);
    setFill(volume);
    const empty = !P.queue.length;
    toggleBtn.disabled = empty && !track;
    $('#btn-prev').disabled = empty;
    $('#btn-next').disabled = empty || (P.repeat !== 'all' && P.index >= P.queue.length - 1);
    renderModes();
    if ('mediaSession' in navigator) navigator.mediaSession.playbackState = track ? (playing ? 'playing' : 'paused') : 'none';
  }

  const REPEAT_LABEL = { off: 'Wiederholen: aus', all: 'Wiederholen: alle Titel', one: 'Wiederholen: aktuellen Titel' };
  const REPEAT_TEXT = { off: 'Wiederholen: aus', all: 'Wiederholen: alle', one: 'Wiederholen: Titel' };

  /* Zufall-/Wiederholen-Knöpfe (Player-Leiste und Warteschlange) auf den aktuellen Stand bringen */
  function paintMode(btn) {
    const isShuffle = btn.id === 'btn-shuffle' || btn.classList.contains('mode-shuffle');
    const key = isShuffle ? `s${P.shuffle}` : `r${P.repeat}`;
    if (btn.dataset.mode === key) return;
    btn.dataset.mode = key;
    const text = btn.classList.contains('button');
    if (isShuffle) {
      btn.setAttribute('aria-pressed', String(P.shuffle));
      btn.title = P.shuffle ? 'Zufallswiedergabe ausschalten' : 'Zufallswiedergabe einschalten';
      btn.replaceChildren(icon('shuffle'), text ? 'Zufall' : '');
    } else {
      btn.removeAttribute('aria-pressed');
      btn.classList.toggle('on', P.repeat !== 'off');
      btn.title = `${REPEAT_LABEL[P.repeat]} – klicken zum Umschalten`;
      if (!text) btn.setAttribute('aria-label', REPEAT_LABEL[P.repeat]);
      btn.replaceChildren(icon(P.repeat === 'one' ? 'repeat-one' : 'repeat'), text ? REPEAT_TEXT[P.repeat] : '');
    }
  }

  function renderModes() {
    for (const btn of document.querySelectorAll('#btn-shuffle, .mode-shuffle, #btn-repeat, .mode-repeat')) paintMode(btn);
  }

  function modeButtons() {
    const shuffleBtn = h('button', { class: 'button small mode-shuffle', type: 'button', onclick: toggleShuffle });
    const repeatBtn = h('button', { class: 'button small mode-repeat', type: 'button', onclick: cycleRepeat });
    paintMode(shuffleBtn);
    paintMode(repeatBtn);
    return [shuffleBtn, repeatBtn];
  }

  async function setMode(body) {
    setServer(await api('/api/player/mode', { method: 'POST', body }));
  }

  async function toggleShuffle() {
    const on = !P.shuffle;
    try {
      if (isServer()) {
        await setMode({ shuffle: on });
      } else {
        if (on && P.queue.length > 1) {
          const order = shuffledOrder(P.queue.length, Math.max(0, P.index));
          P.queue = order.map((i) => P.queue[i]);
          P.order = order;
          P.index = P.index >= 0 ? 0 : -1;
        } else if (!on && P.order && validOrder(P.order, P.queue.length)) {
          const original = new Array(P.queue.length);
          P.order.forEach((orig, i) => { original[orig] = P.queue[i]; });
          if (P.index >= 0) P.index = P.order[P.index];
          P.queue = original;
          P.order = null;
        } else {
          P.order = null;
        }
        P.shuffle = on;
        save();
        renderPlayer();
        queueChanged();
      }
      toast(on ? 'Zufallswiedergabe an.' : 'Zufallswiedergabe aus.');
    } catch (err) { fail(err); }
  }

  async function cycleRepeat() {
    const mode = REPEAT_MODES[(REPEAT_MODES.indexOf(P.repeat) + 1) % REPEAT_MODES.length];
    try {
      if (isServer()) await setMode({ repeat: mode });
      else { P.repeat = mode; save(); renderPlayer(); }
      toast(`${REPEAT_LABEL[mode]}.`);
    } catch (err) { fail(err); }
  }

  /* „Zufällig“: Zufallswiedergabe einschalten und an zufälliger Stelle beginnen */
  async function shufflePlay(ids) {
    if (!ids.length) return;
    if (!P.shuffle) {
      if (isServer()) {
        try { await setMode({ shuffle: true }); } catch (err) { fail(err); return; }
      } else {
        P.shuffle = true;
        renderPlayer();
      }
    }
    await playQueue(ids, Math.floor(Math.random() * ids.length));
  }

  function markPlaying() {
    const id = currentTrack() ? currentTrack().id : null;
    for (const row of view.querySelectorAll('tr[data-id]')) {
      const isQueueRow = row.dataset.queue !== undefined;
      const on = isQueueRow ? Number(row.dataset.queue) === P.index : row.dataset.id === id;
      row.classList.toggle('playing', on);
      if (on) row.setAttribute('aria-current', 'true'); else row.removeAttribute('aria-current');
    }
  }

  function updateMediaSession(track) {
    if (!('mediaSession' in navigator)) return;
    if (!track) { navigator.mediaSession.metadata = null; return; }
    const artwork = track.cover_url ? [{ src: new URL(track.cover_url, location.href).href, sizes: '512x512' }] : [];
    try {
      navigator.mediaSession.metadata = new MediaMetadata({ title: track.title, artist: track.artist, album: track.album, artwork });
    } catch { /* ältere Browser */ }
  }

  function setupMediaSession() {
    if (!('mediaSession' in navigator)) return;
    const handlers = {
      play: () => { if (!isPlaying()) toggle(); },
      pause: () => { if (isPlaying()) toggle(); },
      previoustrack: previous,
      nexttrack: next,
      seekto: (details) => seekTo(details.seekTime * 1000),
    };
    for (const [action, handler] of Object.entries(handlers)) {
      try { navigator.mediaSession.setActionHandler(action, (details) => { if (!$('#shell').hidden) handler(details); }); } catch { /* nicht unterstützt */ }
    }
  }

  /* Browser-Wiedergabe. Die nächste Quelle wird nur für aktivierte Übergänge vorbereitet. */
  let blend = -1, standby, handoffBusy = false, pendingShare = null, lastShare = 0;
  let sleepEnd = 0, sleepGain = 1, timerHandle, transitionHandle, lastStart;
  function sharePosition() {
    if (!currentUser || isServer() || !hasSource() || audio.ended || !P.queue.length ||
        P.queue.length > 10000 || !P.sourceTrack || P.sourceTrack.id !== P.queue[P.index]) return;
    try {
      if (localStorage.getItem(STORE_KEY) !== lastSaved) return;
    } catch { /* privater Modus */ }
    lastShare = Date.now();
    pendingShare = { track_ids: P.queue.slice(), index: P.index,
      position_ms: Math.max(0, Math.round(browserPosition())), device: browserName() };
    if (handoffBusy) return;
    async function send() {
      handoffBusy = true;
      try {
        while (pendingShare) {
          const body = pendingShare;
          pendingShare = null;
          await api('/api/handoff', { method: 'PUT', body }).catch(() => {});
        }
      } finally { handoffBusy = false; }
    }
    send();
  }

  function onPlaying() {
    if (!currentUser || isServer() || !P.sourceTrack || audio.paused) return;
    if (lastStart !== loadSeq) {
      lastStart = loadSeq;
      api('/api/history', { method: 'POST', body: { track_id: P.sourceTrack.id } }).catch(() => {});
    }
    sharePosition();
    prepareNext();
  }

  function sleep(minutes) {
    clearInterval(timerHandle);
    sleepEnd = minutes ? Date.now() + minutes * 60000 : 0;
    sleepGain = 1;
    function tick() {
      const remaining = sleepEnd - Date.now();
      if (sleepEnd && remaining <= 0) {
        audio.pause();
        sleep(0);
        toast('Sleep-Timer beendet.');
        return;
      }
      const gain = sleepEnd ? Math.min(1, remaining / 15000) : 1;
      if (gain !== sleepGain) { sleepGain = gain; applyVolume(); }
      const status = $('#timer-status');
      const text = sleepEnd ? 'Noch ' + Math.ceil(remaining / 60000) + ' Min. · 15 Sekunden Ausblenden' : '';
      if (status && status.textContent !== text) status.textContent = text;
      if (!sleepEnd && $('#sleep')) $('#sleep').value = '0';
    }
    tick();
    applyVolume();
    if (minutes) timerHandle = setInterval(tick, 200);
  }
  function nextIndex() {
    if (P.repeat === 'one') return -1;
    if (P.index + 1 < P.queue.length) return P.index + 1;
    return P.repeat === 'all' && P.queue.length ? 0 : -1;
  }
  function cancelTransition() {
    clearInterval(transitionHandle);
    if (!standby) return;
    const old = standby;
    standby = null;
    if (old.media) {
      old.media.pause();
      old.media.removeAttribute('src');
      old.media.load();
    }
    applyVolume();
  }
  function eligible(candidate) {
    return candidate && candidate.index === nextIndex() && P.queue[candidate.index] === candidate.id &&
      !isServer() && blend >= 0 && candidate.seq === loadSeq;
  }
  function fadeTick() {
    if (!eligible(standby) || audio.paused || audio.seeking) { cancelTransition(); return; }
    const { media } = standby;
    const left = audio.duration - audio.currentTime;
    const overlap = Math.min(blend, audio.duration / 2, media.duration / 2);
    if (overlap > 0 && left <= overlap && media.readyState >= 2 && !standby.started) {
      standby.started = true;
      const upcoming = standby;
      media.play().catch(() => { if (standby === upcoming) cancelTransition(); });
    }
    if (standby.started && overlap > 0 && !media.paused && !media.ended && media.readyState >= 2) {
      standby.ratio = Math.min(1, Math.max(0, 1 - left / overlap));
      applyVolume();
    }
  }
  async function prepareNext() {
    if (eligible(standby)) return;
    cancelTransition();
    const index = nextIndex();
    if (index < 0 || !isPlaying() || isServer() || blend < 0) return;
    const prepared = standby = { index, id: P.queue[index], seq: loadSeq, ratio: 0 };
    try {
      await ensureTracks([prepared.id]);
      if (standby !== prepared || !eligible(prepared)) return;
      const t = prepared.track = cache.get(prepared.id);
      if (!t) return;
      const media = prepared.media = new Audio();
      media.preload = 'auto';
      media.volume = 0;
      const source = new URL(t.stream_url, location.origin);
      if (browserBitrate) source.searchParams.set('bitrate', browserBitrate);
      media.src = source.href;
      media.addEventListener('error', () => { if (standby === prepared) cancelTransition(); });
      if (blend > 0) transitionHandle = setInterval(fadeTick, 50);
    } catch { if (standby === prepared) cancelTransition(); }
  }
  function promoteNext() {
    if (!eligible(standby) || !standby.media || standby.media.readyState < 2 || standby.media.ended) return false;
    const { media, track, index } = standby;
    clearInterval(transitionHandle);
    standby = null;
    ++loadSeq;
    audio.replaceWith(media);
    audio = media;
    audio.id = 'audio';
    P.position = 0;
    P.pendingSeek = null;
    P.sourceTrack = track;
    P.index = index;
    bindAudio(audio);
    applyVolume();
    savePosition();
    queueChanged();
    renderPlayer();
    if (audio.paused) audio.play().catch(() => toast('Zum Fortsetzen auf Abspielen drücken.'));
    else onPlaying();
    return true;
  }

  function tint(art) {
    document.documentElement.style.removeProperty('--album-tint');
    const img = $('img', art);
    if (!img) return;
    const sample = () => {
      if (!art.contains(img) || !img.naturalWidth) return;
      const canvas = document.createElement('canvas');
      canvas.width = canvas.height = 8;
      const ctx = canvas.getContext('2d');
      if (!ctx) return;
      ctx.drawImage(img, 0, 0, 8, 8);
      const data = ctx.getImageData(0, 0, 8, 8).data;
      let best = -1, color;
      for (let i = 0; i < data.length; i += 4) {
        const rgb = data.slice(i, i + 3);
        const score = Math.max(...rgb) - Math.min(...rgb) + Math.max(...rgb) / 4;
        if (score > best) { best = score; color = rgb.join(' '); }
      }
      document.documentElement.style.setProperty('--album-tint', color);
    };
    if (img.complete) sample(); else img.addEventListener('load', sample, { once: true });
  }
  function swipe(el, move) {
    let start = null;
    el.addEventListener('touchstart', e => {
      start = e.touches.length === 1 ? e.touches[0] : null;
    }, { passive: true });
    el.addEventListener('touchcancel', () => { start = null; });
    el.addEventListener('touchend', e => {
      if (!start || !e.changedTouches.length) return;
      const dx = e.changedTouches[0].clientX - start.clientX;
      const dy = e.changedTouches[0].clientY - start.clientY;
      start = null;
      if (Math.abs(dx) < 60 || Math.abs(dx) < Math.abs(dy) * 1.6) return;
      if (e.cancelable) e.preventDefault();
      move(dx < 0);
    }, { passive: false });
  }
  function fullControls(queue) {
    const buttons = h('div', { class: 'buttons' },
      button('Zurück', previous, { iconName: 'prev' }),
      h('button', { type: 'button', class: 'icon play', id: 'full-toggle', onclick: toggle,
        'aria-label': isPlaying() ? 'Pausieren' : 'Abspielen' }, icon(isPlaying() ? 'pause' : 'play')),
      button('Weiter', next, { iconName: 'next' }));
    if (isServer()) return [buttons, queue];
    const mins = sleepEnd ? Math.ceil((sleepEnd - Date.now()) / 60000) : 0;
    const timer = choices('sleep', [[0, 'Aus'], ...[...new Set([5, 15, 30, 45, 60, 90, ...(mins ? [mins] : [])])]
      .map(m => [m, m + ' Min.'])], mins);
    timer.onchange = () => sleep(Number(timer.value));
    const fade = choices('blend', [[-1, 'Standard'], [0, 'Vorab laden'], [2, '2 s überblenden'],
      [3, '3 s überblenden'], [5, '5 s überblenden'], [8, '8 s überblenden']], blend);
    fade.onchange = () => {
      blend = Number(fade.value);
      try { localStorage.setItem('ora.blend', fade.value); } catch { /* privater Modus */ }
      cancelTransition();
      prepareNext();
    };
    return [buttons, h('div', { class: 'fields' }, field('Sleep-Timer', timer), field('Übergang', fade)),
      h('p', { class: 'note', id: 'timer-status', role: 'status' }), queue];
  }

  function bindAudio(el) {
    el.addEventListener('loadedmetadata', () => {
      if (P.pendingSeek != null) {
        try { audio.currentTime = P.pendingSeek / 1000; } catch { /* nicht seekbar */ }
        P.pendingSeek = null;
      }
      renderPlayer();
    });
    let lastSave = 0;
    el.addEventListener('timeupdate', () => {
      if (!P.dragging) renderPlayer();
      if (isPlaying() && Date.now() - lastShare > 15000) sharePosition();
      if (Date.now() - lastSave > 5000) { lastSave = Date.now(); savePosition(); }
    });
    el.addEventListener('playing', onPlaying);
    el.addEventListener('seeking', cancelTransition);
    el.addEventListener('seeked', () => {
      if (!el.paused) prepareNext();
      else if (hasSource() && !isServer() && el.currentTime > 0) { savePosition(); sharePosition(); }
    });
    el.addEventListener('pause', () => {
      if (el.ended) return;
      cancelTransition();
      savePosition();
      sharePosition();
    });
    for (const type of ['play', 'pause', 'durationchange']) el.addEventListener(type, renderPlayer);
    el.addEventListener('ended', () => {
      if (isServer() || !hasSource() || promoteNext()) return;
      cancelTransition();
      if (P.repeat === 'one') { lastStart = null; audio.currentTime = 0; audio.play().catch(() => {}); return; }
      if (P.index < P.queue.length - 1 || (P.repeat === 'all' && P.queue.length)) next({ automatic: true });
      else { audio.currentTime = 0; audio.pause(); P.position = 0; savePosition(); renderPlayer(); }
    });
    el.addEventListener('error', () => {
      if (!hasSource() || isServer()) return;
      const code = audio.error ? audio.error.code : 0;
      const reduced = new URL(audio.src).searchParams.has('bitrate');
      const detail = reduced ? 'Der Sparstream ist nicht verfügbar. Versuche es erneut oder wähle in der Verwaltung die Originalqualität.'
        : code === 4 ? 'Der Titel ist nicht erreichbar oder der Browser unterstützt das Format nicht.' : 'Der Titel konnte nicht geladen werden.';
      toast(detail, true);
      renderPlayer();
    });

  }

  function setupPlayer() {
    $('#now-cover').addEventListener('click', () => {
      const track = currentTrack();
      if (!track) return;
      const queue = h('a', { class: 'button', href: '#/warteschlange', onclick: closeDialog }, icon('queue'), 'Warteschlange');
      openDialog('Jetzt läuft', [h('div', { id: 'track-detail', 'aria-live': 'polite' }), ...fullControls(queue)]);
      swipe($('#track-detail'), left => left ? next() : previous());
      if (!matchMedia('(prefers-reduced-motion: reduce)').matches && dialog.animate) {
        const a = $('#now-cover').getBoundingClientRect(), b = dialog.getBoundingClientRect();
        const dx = a.left + a.width / 2 - b.left - b.width / 2;
        const dy = a.top + a.height / 2 - b.top - b.height / 2;
        dialog.animate([{ transform: 'translate(' + dx + 'px,' + dy + 'px) scale(.12)', opacity: .25 },
          { transform: 'none', opacity: 1 }], { duration: 280, easing: 'cubic-bezier(.2,.8,.2,1)' });
      }
      renderDetail(track);
      $('#dialog-close').focus();
    });
    toggleBtn.addEventListener('click', toggle);
    $('#btn-next').addEventListener('click', next);
    $('#btn-prev').addEventListener('click', previous);
    $('#btn-shuffle').addEventListener('click', toggleShuffle);
    $('#btn-repeat').addEventListener('click', cycleRepeat);
    $('#dialog-close').addEventListener('click', closeDialog);
    dialog.addEventListener('click', (event) => { if (event.target === dialog) closeDialog(); });
    seek.addEventListener('input', () => {
      P.dragging = true;
      $('#time-pos').textContent = fmt(Number(seek.value));
      seek.setAttribute('aria-valuetext', `${fmt(Number(seek.value))} von ${fmt(duration())}`);
      setFill(seek);
    });
    seek.addEventListener('change', () => {
      P.dragging = false;
      seekTo(Number(seek.value));
    });
    volume.addEventListener('input', () => { setFill(volume); changeVolume(Number(volume.value)); });
    targetSelect.addEventListener('change', () => switchTarget(targetSelect.value));

    bindAudio(audio);
    swipe($('.now'), left => left ? next() : previous());
    try {
      const v = localStorage.getItem('ora.blend');
      if (v !== null && [0, 2, 3, 5, 8].includes(+v)) blend = +v;
    } catch { /* privater Modus */ }

    document.addEventListener('keydown', (event) => {
      if (event.repeat || event.ctrlKey || event.metaKey || event.altKey || event.isComposing) return;
      if ($('#shell').hidden || dialog.open || event.target.closest('input, textarea, select, [contenteditable]')) return;
      if (event.key === '/') {
        event.preventDefault();
        $('#search').focus();
        $('#search').select();
        return;
      }
      if (event.code !== 'Space' || event.target.closest('button, a')) return;
      event.preventDefault();
      toggle();
    });
    document.addEventListener('visibilitychange', () => {
      if (!document.hidden) {
        poll();
        if (currentRoute === 'start' && !dialog.open && !isPlaying()) route({ quiet: true });
      } else if (isPlaying() && !isServer()) sharePosition();
    });
    window.addEventListener('pagehide', savePosition);
    setInterval(() => { if (isServer() && !P.dragging) renderPlayer(); }, 500);
    setupMediaSession();
  }

  /* ---------- Bausteine ---------- */

  function record(album) {
    return h('a', { class: 'record', href: '#/album/' + encodeURIComponent(album.id), 'data-filter': fold(`${album.title} ${album.artist}`) },
      h('div', { class: 'sleeve' }, cover(album.cover_url, album.id)),
      h('div', { class: 'title', text: album.title }),
      h('div', { class: 'meta' }, h('span', { text: album.artist || '' }), album.year ? h('span', { class: 'year', text: album.year }) : null));
  }

  function shelf(albums) {
    return h('div', { class: 'shelf' }, albums.map(record));
  }

  function miniButton(name, label, onclick, cls = '') {
    return h('button', { class: cls ? `mini ${cls}` : 'mini', type: 'button', 'aria-label': label, title: label,
      onclick: (event) => { event.stopPropagation(); onclick(); } }, icon(name));
  }

  /* ---------- Dialog ---------- */

  const dialog = $('#dialog');

  function renderDetail(track) {
    $('#track-detail').replaceChildren(
      h('div', { class: 'artwork' }, cover(track.cover_url, track.album_id || track.id)),
      h('h3', { text: track.title }),
      h('p', { text: [track.artist, track.album].filter(Boolean).join(' · ') }),
      h('p', { class: 'muted', text: [track.year, track.duration_ms && fmt(track.duration_ms)].filter(Boolean).join(' · ') }));
  }

  function openDialog(title, nodes) {
    $('#dialog-title').textContent = title;
    const body = $('#dialog-body');
    body.replaceChildren();
    append(body, [nodes]);
    if (!dialog.open) dialog.showModal();
    const first = body.querySelector('input, button:not([disabled]), a[href]');
    if (first) first.focus();
  }

  function closeDialog() {
    if (dialog.open) dialog.close();
  }

  let formSeq = 0;
  /* Formular für einen Playlist-Namen; onSubmit(name) wirft bei Fehlern */
  function playlistForm(labelText, submitText, onSubmit, value = '') {
    const id = `pl-name-${++formSeq}`;
    const error = h('p', { class: 'form-error', role: 'alert', id: `${id}-error` });
    const input = h('input', { id, type: 'text', maxlength: '100', required: true, autocomplete: 'off',
      'aria-describedby': `${id}-error`, value });
    const submit = h('button', { class: 'button primary', type: 'submit', text: submitText });
    const form = h('form', { class: 'pl-form', novalidate: true },
      h('label', { for: id, text: labelText }),
      h('div', { class: 'pl-row' }, input, submit),
      error);
    form.addEventListener('submit', async (event) => {
      event.preventDefault();
      const name = input.value.trim();
      error.textContent = '';
      if (!name) { error.textContent = 'Bitte gib einen Namen ein.'; input.focus(); return; }
      submit.disabled = true;
      try { await onSubmit(name); } catch (err) {
        error.textContent = err.message || 'Das hat nicht geklappt.';
      } finally { if (submit.isConnected) submit.disabled = false; }
    });
    return form;
  }

  /* Titel zu einer (neuen) Playlist hinzufügen */
  async function pickPlaylist(ids) {
    if (!ids.length) return;
    let items;
    try { ({ items } = await api('/api/playlists')); } catch (err) { fail(err); return; }
    const count = plural(ids.length, 'Titel', 'Titel');
    const add = async (pl) => {
      try {
        await api(`/api/playlists/${encodeURIComponent(pl.id)}/tracks`, { method: 'POST', body: { track_ids: ids } });
        closeDialog();
        toast(`${count} zu „${pl.name}“ hinzugefügt.`);
        if (currentRoute === 'playlists' || currentRoute === 'playlist') route({ quiet: true });
      } catch (err) { fail(err); }
    };
    const list = items.length
      ? h('ul', { class: 'menu' }, items.map((pl) => h('li', null,
        h('button', { class: 'menu-item', type: 'button', onclick: () => add(pl) },
          icon('playlist'), h('span', { text: pl.name }), h('span', { class: 'menu-meta', text: plural(pl.track_count, 'Titel', 'Titel') })))))
      : h('p', { class: 'menu-head', text: 'Du hast noch keine Playlist.' });
    const form = playlistForm('Neue Playlist', 'Anlegen und hinzufügen', async (name) => {
      await api('/api/playlists', { method: 'POST', body: { name, track_ids: ids } });
      closeDialog();
      toast(`Playlist „${name}“ mit ${count} angelegt.`);
      if (currentRoute === 'playlists') route({ quiet: true });
    });
    openDialog(`${count} zur Playlist`, [list, form]);
  }

  async function setFavorite(t, on) {
    await api('/api/favorites/' + encodeURIComponent(t.id), { method: on ? 'PUT' : 'DELETE' });
    t.favorite = on;
    const cached = cache.get(t.id);
    if (cached) cached.favorite = on;
  }

  function favButton(t, onUnfavorite, group) {
    const btn = h('button', { class: 'mini fav', type: 'button', 'aria-label': `Favorit: ${t.title}` });
    const paint = () => {
      btn.setAttribute('aria-pressed', String(Boolean(t.favorite)));
      btn.title = t.favorite ? 'Aus den Favoriten entfernen' : 'Zu den Favoriten';
      btn.replaceChildren(icon(t.favorite ? 'heart-fill' : 'heart'));
    };
    group.push({ btn, track: t, paint });
    paint();
    btn.addEventListener('click', async (event) => {
      event.stopPropagation();
      const on = !t.favorite;
      for (const heart of group) heart.btn.disabled = true;
      try {
        await setFavorite(t, on);
        for (const heart of group) {
          heart.track.favorite = on;
          heart.paint();
        }
        toast(on ? `„${t.title}“ ist jetzt ein Favorit.` : `„${t.title}“ aus den Favoriten entfernt.`);
        if (!on && onUnfavorite) onUnfavorite();
      } catch (err) { fail(err); } finally {
        for (const heart of group) heart.btn.disabled = false;
      }
    });
    return btn;
  }

  /* Aktionsmenü für einen Titel (vor allem auf schmalen Bildschirmen) */
  function trackMenu(t, extra, favBtn, queueIndex = null) {
    const inQueue = queueIndex !== null;
    const queueAtOpen = inQueue ? P.queue : null;
    const entries = inQueue && isServer() ? serverEntries : null;
    const items = [
      !inQueue ? ['next-up', 'Als Nächstes abspielen', () => enqueue([t.id], true)] : null,
      !inQueue ? ['queue', 'Zur Warteschlange hinzufügen', () => enqueue([t.id])] : null,
      inQueue && queueIndex !== P.index && queueIndex !== P.index + 1
        ? ['next-up', 'Als Nächstes abspielen', () => moveInQueue(queueIndex, queueIndex < P.index ? P.index : P.index + 1)] : null,
      inQueue && queueIndex > 0 ? ['up', 'Nach oben', () => moveInQueue(queueIndex, queueIndex - 1)] : null,
      inQueue && queueIndex < P.queue.length - 1 ? ['down', 'Nach unten', () => moveInQueue(queueIndex, queueIndex + 1)] : null,
      inQueue ? ['remove', 'Aus der Warteschlange entfernen', () => removeAt(queueIndex, entries)] : null,
      ['plus', 'Zur Playlist hinzufügen …', () => pickPlaylist([t.id])],
      [t.favorite ? 'heart-fill' : 'heart', t.favorite ? 'Aus den Favoriten entfernen' : 'Zu den Favoriten', () => favBtn.click()],
      t.album_id ? ['disc', 'Zum Album', () => { location.hash = '#/album/' + encodeURIComponent(t.album_id); }] : null,
      isAdmin ? ['note', 'Titel bearbeiten', () => editTrack(t)] : null,
      ...extra,
    ].filter(Boolean);
    openDialog(t.title, [
      h('p', { class: 'menu-head', text: [t.artist, t.album].filter(Boolean).join(' · ') }),
      h('ul', { class: 'menu' }, items.map(([name, label, action]) => h('li', null,
        h('button', { class: 'menu-item', type: 'button', onclick: () => {
          closeDialog();
          if (inQueue && queueAtOpen.join() !== P.queue.join()) {
            toast('Die Warteschlange hat sich inzwischen geändert. Öffne das Menü erneut.');
            return;
          }
          action();
        } }, icon(name), h('span', { text: label }))))),
    ]);
  }

  /* list: Titel; options.play(i) startet die Wiedergabe ab i; options.queue = Ansicht der Warteschlange */
  /* ops(t, i): weitere Knöpfe; menu(t, i): weitere Menüeinträge [icon, Text, Aktion];
     onUnfavorite: nach dem Entfernen eines Favoriten */
  function trackTable(list, { play, numbers = 'index', album = true, queue = false, offset = 0, ops: extraOps = null, menu = null, onUnfavorite = null } = {}) {
    const multiDisc = new Set(list.map((t) => t.disc_no || 1)).size > 1;
    const number = (t, i) => {
      if (numbers !== 'track' || !t.track_no) return i + 1;
      return multiDisc ? `${t.disc_no || 1}.${String(t.track_no).padStart(2, '0')}` : t.track_no;
    };
    // Derselbe Song kann mehrfach in einer Playlist stehen, jeweils an einer eigenen Position.
    const hearts = new Map();
    const entries = queue && isServer() ? serverEntries : null;
    const rows = list.map((t, local) => {
      const i = offset + local;
      if (t.unavailable) {
        return h('tr', { class: 'unavailable', 'data-id': t.id, 'data-queue': i },
          h('td', { class: 'num', text: i + 1 }),
          h('td', { colspan: 3, text: 'Titel derzeit nicht verfügbar' }),
          h('td', { class: 'ops' }, miniButton('remove', 'Aus der Warteschlange entfernen', () => removeAt(i, entries))));
      }
      if (!hearts.has(t.id)) hearts.set(t.id, []);
      const fav = favButton(t, onUnfavorite, hearts.get(t.id));
      const more = extraOps ? extraOps(t, i) : [];
      const ops = queue
        ? [fav, miniButton('more', `Weitere Aktionen für ${t.title}`, () => trackMenu(t, [], fav, i)),
           miniButton('remove', 'Aus der Warteschlange entfernen', () => removeAt(i, entries), 'wide-op')]
        : [fav,
           miniButton('next-up', 'Als Nächstes abspielen', () => enqueue([t.id], true), 'wide-op'),
           miniButton('queue', 'Zur Warteschlange hinzufügen', () => enqueue([t.id]), 'wide-op'),
           miniButton('plus', 'Zur Playlist hinzufügen', () => pickPlaylist([t.id]), 'wide-op'),
           ...more,
           miniButton('more', `Weitere Aktionen für ${t.title}`, () => trackMenu(t, menu ? menu(t, i) : [], fav), 'narrow-op')];
      const row = h('tr', { class: 'row', 'data-id': t.id, onclick: () => play(i) },
        h('td', { class: 'num', text: number(t, i) }),
        h('td', null, h('div', { class: 'cell-track' },
          h('div', { class: 'thumb' }, cover(t.cover_url, t.album_id || t.id)),
          h('div', null,
            h('button', { class: 'play-btn t-title', type: 'button', text: t.title,
              onclick: (event) => { event.stopPropagation(); play(i); } }),
            h('div', { class: 't-sub', text: t.artist })))),
        album ? h('td', { class: 'hide-s' }, h('a', { href: '#/album/' + encodeURIComponent(t.album_id), text: t.album,
          onclick: (event) => event.stopPropagation() })) : null,
        h('td', { class: 'dur', text: fmt(t.duration_ms) }),
        h('td', { class: 'ops' }, ops));
      if (queue) {
        row.dataset.queue = String(i);
        const snapshot = P.queue;
        swipe(row, left => {
          if (P.queue !== snapshot) return;
          const target = left ? i + 1 : i - 1;
          if (target >= 0 && target < snapshot.length) moveInQueue(i, target);
        });
      }
      return row;
    });
    return h('table', { class: album ? 'tracks with-album' : 'tracks' },
      h('thead', null, h('tr', null,
        h('th', { class: 'num' }, h('span', { class: 'sr', text: 'Nummer' }), '#'),
        h('th', { text: 'Titel' }),
        album ? h('th', { class: 'hide-s', text: 'Album' }) : null,
        h('th', { class: 'dur', text: 'Dauer' }),
        h('th', null, h('span', { class: 'sr', text: 'Aktionen' })))),
      h('tbody', null, rows));
  }

  function head(title, sub, ...actions) {
    return h('div', { class: 'head' },
      h('div', null, h('h1', { text: title }), sub ? h('p', { class: 'sub', text: sub }) : null),
      actions.length ? h('div', { class: 'actions' }, actions) : null);
  }

  function button(label, onclick, { primary = false, iconName = null, danger = false, small = false } = {}) {
    const cls = ['button', primary && 'primary', danger && 'danger', small && 'small'].filter(Boolean).join(' ');
    return h('button', { class: cls, type: 'button', onclick }, iconName ? icon(iconName) : null, label);
  }

  /* Knopf, der während der Aktion gesperrt ist */
  function busy(btn, work) {
    return async () => {
      btn.disabled = true;
      try { await work(); } catch (err) { fail(err); } finally { if (btn.isConnected) btn.disabled = false; }
    };
  }

  async function viewFavorites() {
    const { items } = await api('/api/favorites');
    remember(items);
    if (!items.length) {
      return [head('Favoriten'), empty('Noch keine Favoriten. Tippe bei einem Titel auf das Herz, dann landet er hier.')];
    }
    const ids = items.map((t) => t.id);
    const total = items.reduce((sum, t) => sum + (t.duration_ms || 0), 0);
    return [
      head('Favoriten', `${plural(items.length, 'Titel', 'Titel')}, ${fmtLong(total)}`, ...libraryActions(ids)),
      trackTable(items, { play: (i) => playQueue(ids, i), onUnfavorite: () => route({ quiet: true }) }),
    ];
  }

  const playlistHref = (id) => '#/playlist/' + encodeURIComponent(id);

  function playlistTile({ href, name, meta, coverUrl, iconName, cls = '' }) {
    return h('a', { class: `record playlist ${cls}`.trim(), href, 'data-filter': fold(name) },
      h('div', { class: 'sleeve' }, coverUrl ? cover(coverUrl) : h('div', { class: 'cover-blank' }, icon(iconName))),
      h('div', { class: 'title', text: name }),
      h('div', { class: 'meta' }, h('span', { text: meta })));
  }

  async function viewPlaylists() {
    const [{ items }, favs] = await Promise.all([api('/api/playlists'), api('/api/favorites')]);
    const tiles = [
      playlistTile({ href: '#/favoriten', name: 'Favoriten', meta: plural(favs.items.length, 'Titel', 'Titel'), iconName: 'heart-fill', cls: 'favorites' }),
      ...items.map((pl) => playlistTile({ href: playlistHref(pl.id), name: pl.name,
        meta: plural(pl.track_count, 'Titel', 'Titel'), coverUrl: pl.cover_url, iconName: 'playlist' })),
    ];
    const form = playlistForm('Neue Playlist', 'Anlegen', async (name) => {
      const pl = await api('/api/playlists', { method: 'POST', body: { name } });
      toast(`Playlist „${name}“ angelegt.`);
      location.hash = playlistHref(pl.id);
    });
    return [
      head('Playlists', items.length ? plural(items.length, 'Playlist', 'Playlists') : 'Noch keine eigene Playlist'),
      h('section', { class: 'section' }, h('div', { class: 'shelf' }, tiles)),
      h('section', { class: 'section' }, h('div', { class: 'panel' }, form,
        h('p', { class: 'pl-hint', text: 'Titel fügst du über das Plus-Symbol (auf dem Handy über „…“) bei jedem Titel oder in der Warteschlange hinzu.' }))),
    ];
  }

  async function viewPlaylist(id) {
    const data = await api('/api/playlists/' + encodeURIComponent(id));
    const pl = data.playlist;
    const tracks = remember(data.tracks);
    const ids = tracks.map((t) => t.id);
    const base = '/api/playlists/' + encodeURIComponent(pl.id);
    // Pro Zeile ein eigenes Objekt. Lücken stehen für ausgeblendete Titel und zählen mit.
    const order = [];
    for (const t of tracks) order[t.position] = t;
    let version = pl.updated_at;
    let pending = Promise.resolve();
    let failed = false;
    const edit = (work, onError = fail) => {
      const current = pending = pending.then(async () => {
        if (failed) return;
        try {
          const result = await work('?expected_updated_at=' + encodeURIComponent(version));
          if (result) version = result.updated_at;
        } catch (err) {
          failed = true; // Weitere Klicks würden sich auf unbestätigte Positionen beziehen.
          onError(err);
        }
      });
      return current.then(() => {
        if (current === pending && currentRoute === 'playlist' && parseHash().arg === id) return route({ quiet: true });
      });
    };
    const moveBy = (t, step) => edit(async (query) => {
      const from = order.indexOf(t);
      if (from < 0) return;
      let to = from + step;
      while (to >= 0 && to < order.length && !order[to]) to += step;
      if (!order[to]) return;
      const result = await api(base + '/move' + query, { method: 'POST', body: { from_position: from, to_position: to } });
      order.splice(to, 0, order.splice(from, 1)[0]);
      return result;
    });
    const removeOne = (t) => edit(async (query) => {
      const position = order.indexOf(t);
      if (position < 0) return;
      const result = await api(`${base}/tracks/${position}` + query, { method: 'DELETE' });
      order.splice(position, 1);
      toast(`„${t.title}“ aus der Playlist entfernt.`);
      return result;
    });
    const rename = () => openDialog('Playlist umbenennen', playlistForm('Name', 'Speichern', (name) => edit(async (query) => {
      const result = await api(base + query, { method: 'PATCH', body: { name } });
      closeDialog();
      toast('Playlist umbenannt.');
      return result;
    }, (err) => { closeDialog(); fail(err); }), pl.name));
    const remove = () => openDialog('Playlist löschen?', [
      h('p', { text: `„${pl.name}“ wird gelöscht. Die Titel selbst bleiben in der Bibliothek.` }),
      h('div', { class: 'dialog-actions' },
        button('Abbrechen', closeDialog),
        button('Löschen', async () => {
          try {
            await api(base, { method: 'DELETE' });
            closeDialog();
            toast(`Playlist „${pl.name}“ gelöscht.`);
            location.hash = '#/playlists';
          } catch (err) { fail(err); }
        }, { danger: true, iconName: 'remove' })),
    ]);
    const last = tracks.length - 1;
    const facts = [plural(tracks.length, 'Titel', 'Titel')];
    if (tracks.length) facts.push(fmtLong(tracks.reduce((sum, t) => sum + (t.duration_ms || 0), 0)));
    const rowOps = (t, i) => {
      const up = miniButton('up', 'Nach oben', () => moveBy(t, -1), 'wide-op');
      const down = miniButton('down', 'Nach unten', () => moveBy(t, 1), 'wide-op');
      up.disabled = i === 0;
      down.disabled = i === last;
      return [up, down, miniButton('remove', 'Aus der Playlist entfernen', () => removeOne(t), 'wide-op')];
    };
    const rowMenu = (t, i) => [
      i > 0 ? ['up', 'Nach oben', () => moveBy(t, -1)] : null,
      i < last ? ['down', 'Nach unten', () => moveBy(t, 1)] : null,
      ['remove', 'Aus der Playlist entfernen', () => removeOne(t)],
    ].filter(Boolean);
    return [
      h('div', { class: 'album-head' },
        h('div', { class: 'sleeve' }, pl.cover_url ? cover(pl.cover_url) : h('div', { class: 'cover-blank playlist-blank' }, icon('playlist'))),
        h('div', null,
          h('p', { class: 'by', text: 'Playlist' }),
          h('h1', { text: pl.name }),
          h('ul', { class: 'facts' }, facts.map((f) => h('li', { text: f }))),
          h('div', { class: 'actions' },
            tracks.length ? libraryActions(ids) : null,
            button('Umbenennen', rename, { iconName: 'edit' }),
            button('Löschen', remove, { danger: true, iconName: 'remove' })))),
      tracks.length
        ? h('section', { class: 'section' }, trackTable(tracks, { play: (i) => playQueue(ids, i), ops: rowOps, menu: rowMenu }))
        : empty('Diese Playlist ist leer. Füge Titel über das Plus-Symbol (auf dem Handy über „…“) bei einem Titel oder aus der Warteschlange hinzu.'),
    ];
  }

  function libraryActions(ids) {
    return [
      button('Abspielen', () => playQueue(ids, 0), { primary: true, iconName: 'play' }),
      button('Zufällig', () => shufflePlay(ids), { iconName: 'shuffle' }),
      button('Anhängen', () => enqueue(ids), { iconName: 'queue' }),
    ];
  }

  const empty = (text) => h('p', { class: 'empty', text });

  /* ---------- Ansichten ---------- */

  async function viewAlbums() {
    const { items } = await api('/api/albums');
    if (!items.length) {
      return [head('Alben'), empty('Noch keine Musik gefunden. Lege Dateien in den Musikordner – sie werden automatisch erkannt (oder unter „Verwaltung“ neu scannen).')];
    }
    const grid = shelf(items);
    const count = plural(items.length, 'Album', 'Alben');
    const reset = button('Filter löschen', () => {
      filter.value = '';
      filter.dispatchEvent(new Event('input'));
      filter.focus();
    });
    const nothing = h('div', { class: 'empty', hidden: true }, h('p', { text: 'Kein Album passt zum Filter.' }), reset);
    const layout = h('div', { class: 'layout-switch', role: 'group', 'aria-label': 'Albenansicht' });
    for (const [mode, label] of [['grid', 'Rasteransicht'], ['list', 'Listenansicht']]) {
      layout.append(h('button', { type: 'button', 'aria-label': label, title: label, 'data-mode': mode,
        onclick: () => {
          changeLayout(mode);
          try { localStorage.setItem('ora.albums', mode); } catch { /* privater Modus */ }
        } }, icon(mode)));
    }
    function changeLayout(mode) {
      grid.classList.toggle('as-list', mode === 'list');
      for (const btn of layout.children) btn.setAttribute('aria-pressed', String(btn.dataset.mode === mode));
    }
    let mode;
    try { mode = localStorage.getItem('ora.albums'); } catch { /* privater Modus */ }
    changeLayout(mode === 'list' ? 'list' : 'grid');
    const filter = h('input', { type: 'search', class: 'filter', placeholder: 'Alben filtern', 'aria-label': 'Alben filtern',
      oninput: () => {
        const q = fold(filter.value.trim());
        let shown = 0;
        for (const el of grid.children) {
          const hit = !q || el.dataset.filter.includes(q);
          el.hidden = !hit;
          if (hit) shown += 1;
        }
        nothing.hidden = shown > 0;
        status.textContent = q ? shown + ' von ' + count : count;
      } });
    const heading = head('Alben', count, filter, layout);
    const status = $('.sub', heading);
    status.setAttribute('role', 'status');
    return [heading, grid, nothing];
  }

  async function viewAlbum(id) {
    const data = await api('/api/albums/' + encodeURIComponent(id));
    const { album, tracks } = data;
    remember(tracks);
    const ids = tracks.map((t) => t.id);
    const facts = [album.year, plural(tracks.length, 'Titel', 'Titel'), fmtLong(album.duration_ms)].filter(Boolean);
    return [
      h('div', { class: 'album-head' },
        h('div', { class: 'sleeve' }, cover(album.cover_url, album.id)),
        h('div', null,
          h('h1', { text: album.title }),
          h('p', { class: 'by' }, h('a', { href: '#/interpret/' + encodeURIComponent(album.artist), text: album.artist })),
          h('ul', { class: 'facts' }, facts.map((f) => h('li', { text: f }))),
          h('div', { class: 'actions' }, libraryActions(ids)))),
      trackTable(tracks, { play: (i) => playQueue(ids, i), numbers: 'track', album: false }),
    ];
  }

  async function viewArtists() {
    const { items } = await api('/api/artists');
    if (!items.length) return [head('Interpreten'), empty('Noch keine Interpreten in der Bibliothek.')];
    const groups = new Map();
    for (const artist of items) {
      const first = fold(artist.name).charAt(0).toLocaleUpperCase('de-DE');
      const key = /[A-Z]/.test(first) ? first : '#';
      if (!groups.has(key)) groups.set(key, []);
      groups.get(key).push(artist);
    }
    const keys = [...groups.keys()].sort((a, b) => (a === '#') - (b === '#') || a.localeCompare(b));
    return [
      head('Interpreten', plural(items.length, 'Interpret', 'Interpreten')),
      h('div', { class: 'letters' }, keys.map((key) => h('section', { class: 'letter' },
        h('h2', { text: key }),
        groups.get(key).map((a) => h('a', { href: '#/interpret/' + encodeURIComponent(a.name) },
          h('span', { text: a.name }),
          h('span', { text: `${plural(a.album_count, 'Album', 'Alben')}, ${plural(a.track_count, 'Titel', 'Titel')}` })))))),
    ];
  }

  async function viewArtist(name) {
    const artist = encodeURIComponent(name);
    const [{ items }, { items: albums }] = await Promise.all([
      api('/api/tracks?limit=5000&artist=' + artist),
      api('/api/albums?artist=' + artist),
    ]);
    remember(items);
    if (!items.length) return [head(name), empty('Von diesem Interpreten ist nichts in der Bibliothek.')];
    const ids = items.map((t) => t.id);
    const sub = `${plural(albums.length, 'Album', 'Alben')}, ${plural(items.length, 'Titel', 'Titel')}`;
    return [
      head(name, sub, ...libraryActions(ids)),
      h('section', { class: 'section' }, h('h2', { text: 'Alben' }), shelf(albums)),
      h('section', { class: 'section' }, h('h2', { text: 'Titel' }), trackTable(items, { play: (i) => playQueue(ids, i) })),
    ];
  }

  const folderHref = (path) => '#/ordner/' + encodeURIComponent(path);

  function folderTile(folder) {
    return h('a', { class: 'record folder', href: folderHref(folder.path), 'data-filter': fold(folder.name) },
      h('div', { class: 'sleeve' }, folder.cover_url ? cover(folder.cover_url) : h('div', { class: 'cover-blank' }, icon('folder')),
        h('span', { class: 'folder-badge' }, icon('folder'))),
      h('div', { class: 'title', text: folder.name }),
      h('div', { class: 'meta' }, h('span', { text: plural(folder.track_count, 'Titel', 'Titel') })));
  }

  async function viewFolders(path) {
    const data = await api('/api/folders?path=' + encodeURIComponent(path || ''));
    remember(data.tracks);
    const ids = data.tracks.map((t) => t.id);
    const title = data.name || 'Ordner';
    const crumbs = [];
    if (data.path) {
      let acc = '';
      crumbs.push(h('a', { href: '#/ordner', text: 'Musik' }));
      const parts = data.path.split('/');
      parts.forEach((part, i) => {
        acc = acc ? `${acc}/${part}` : part;
        crumbs.push(h('span', { class: 'sep', 'aria-hidden': 'true', text: '/' }));
        crumbs.push(i === parts.length - 1 ? h('span', { 'aria-current': 'page', text: part }) : h('a', { href: folderHref(acc), text: part }));
      });
    }
    const facts = [data.folders.length ? plural(data.folders.length, 'Ordner', 'Ordner') : null,
      data.tracks.length ? plural(data.tracks.length, 'Titel', 'Titel') : null].filter(Boolean).join(', ');
    const parts = [];
    if (crumbs.length) parts.push(h('nav', { class: 'crumbs', 'aria-label': 'Ordnerpfad' }, crumbs));
    parts.push(head(title, facts || null, ...(ids.length ? libraryActions(ids) : [])));
    if (!data.folders.length && !data.tracks.length) {
      parts.push(empty('Noch keine Musik gefunden. Lege Dateien in den Musikordner – sie werden automatisch erkannt (oder unter „Verwaltung“ neu scannen).'));
      return parts;
    }
    if (data.folders.length) {
      const grid = h('div', { class: 'shelf' }, data.folders.map(folderTile));
      parts.push(data.tracks.length ? h('section', { class: 'section' }, h('h2', { text: 'Ordner' }), grid) : grid);
    }
    if (data.tracks.length) {
      const table = trackTable(data.tracks, { play: (i) => playQueue(ids, i), numbers: 'index' });
      parts.push(data.folders.length ? h('section', { class: 'section' }, h('h2', { text: 'Titel' }), table) : table);
    }
    return parts;
  }

  const PAGE = 100;
  function pageLinks(name, page, pages) {
    if (pages <= 1) return null;
    return h('nav', { class: 'pager', 'aria-label': 'Seiten' },
      page > 1 ? h('a', { class: 'button small', href: `#/${name}/${page - 1}`, text: 'Zurück' }) : null,
      h('span', { text: `Seite ${page} von ${pages}` }),
      page < pages ? h('a', { class: 'button small', href: `#/${name}/${page + 1}`, text: 'Weiter' }) : null);
  }

  async function viewTracks(arg) {
    const page = Math.max(1, parseInt(arg, 10) || 1);
    const data = await api(`/api/tracks?limit=${PAGE}&offset=${(page - 1) * PAGE}`);
    remember(data.items);
    if (!data.total) return [head('Titel'), empty('Noch keine Titel in der Bibliothek.')];
    const pages = Math.ceil(data.total / PAGE);
    if (page > pages) return viewTracks(String(pages));
    const ids = data.items.map((t) => t.id);
    const all = (mixed) => button(mixed ? 'Alle mischen' : 'Alle abspielen', async (event) => {
      const btn = event.currentTarget;
      await busy(btn, async () => {
        const list = pages > 1 ? (await api('/api/tracks/ids')).track_ids : ids;
        if (!btn.isConnected || !list.length) return;
        if (mixed) await shufflePlay(list);
        else await playQueue(list);
      })();
    }, { primary: !mixed, iconName: mixed ? 'shuffle' : 'play' });
    return [
      head('Titel', plural(data.total, 'Titel', 'Titel'), all(false), all(true),
        pages > 1 ? button('Seite abspielen', () => playQueue(ids, 0), { iconName: 'play' }) : null),
      trackTable(data.items, { play: (i) => playQueue(ids, i), numbers: 'index' }),
      pageLinks('titel', page, pages),
    ];
  }

  async function viewSearch(q) {
    if (document.activeElement !== $('#search')) $('#search').value = q;
    if (!q.trim()) return [head('Suche'), empty('Gib oben einen Suchbegriff ein.')];
    const data = await api('/api/search?q=' + encodeURIComponent(q.trim()));
    remember(data.tracks);
    const parts = [head(`Suche: „${q}“`)];
    if (!data.tracks.length && !data.albums.length && !data.artists.length) {
      parts.push(empty('Nichts gefunden. Prüfe die Schreibweise oder suche nach einem Teil des Namens.'));
      return parts;
    }
    if (data.artists.length) {
      parts.push(h('section', { class: 'section' }, h('h2', { text: 'Interpreten' }),
        h('div', { class: 'letters' }, h('div', { class: 'letter' }, data.artists.map((a) => h('a', { href: '#/interpret/' + encodeURIComponent(a.name) },
          h('span', { text: a.name }), h('span', { text: plural(a.track_count, 'Titel', 'Titel') })))))));
    }
    if (data.albums.length) parts.push(h('section', { class: 'section' }, h('h2', { text: 'Alben' }), shelf(data.albums)));
    if (data.tracks.length) {
      const ids = data.tracks.map((t) => t.id);
      parts.push(h('section', { class: 'section' }, h('h2', { text: 'Titel' }),
        trackTable(data.tracks, { play: (i) => playQueue(ids, i) })));
    }
    return parts;
  }

  let queuePage = 1;
  const playingPage = () => Math.floor(Math.max(0, P.index) / PAGE) + 1;

  async function viewQueue(arg) {
    const where = isServer() ? 'Server-Lautsprecher' : 'dieser Browser';
    if (!P.queue.length) return [head('Warteschlange', `Wiedergabe über ${where}`), empty('Die Warteschlange ist leer. Titel auswählen.')];
    const pages = Math.ceil(P.queue.length / PAGE);
    const page = Math.max(1, Math.min(pages, parseInt(arg, 10) || playingPage()));
    queuePage = page;
    const offset = (page - 1) * PAGE;
    const ids = P.queue.slice(offset, offset + PAGE);
    await ensureTracks(ids);
    const list = ids.map((id) => cache.get(id) || { id, unavailable: true });
    const length = fmtLong(list.reduce((sum, t) => sum + (t.duration_ms || 0), 0));
    const durationHint = pages > 1 ? `diese Seite ${length}` : length;
    return [
      head('Warteschlange', `${P.queue.length} Titel, ${durationHint}. Wiedergabe über ${where}.`,
        ...modeButtons(),
        pages > 1 ? h('a', { class: 'button', href: '#/warteschlange', 'data-current-page': true,
          text: 'Zum aktuellen Titel', hidden: page === playingPage() }) : null,
        button('Zur Playlist', () => pickPlaylist(P.queue.slice()), { iconName: 'plus' }),
        button(isServer() ? 'Stoppen' : 'Leeren', clearQueue, { danger: true })),
      pageLinks('warteschlange', page, pages),
      trackTable(list, { play: playAt, queue: true, offset }),
    ];
  }

  let viewTimer = null;
  const SCAN_STEPS = [[0, 'Aus'], [60, 'jede Minute'], [120, 'alle 2 Minuten'], [300, 'alle 5 Minuten'], [900, 'alle 15 Minuten'], [3600, 'jede Stunde']];

  const linkTo = (href, text) => h('a', { class: 'button', href, text });
  const field = (label, el) => h('label', { class: 'control' }, label, el);
  function action(label, work, options) {
    const btn = button(label, null, options);
    btn.addEventListener('click', busy(btn, work));
    return btn;
  }
  function submitForm(form, fn) {
    const alert = h('p', { class: 'form-error', role: 'alert' });
    form.append(alert);
    form.addEventListener('submit', async e => {
      e.preventDefault();
      const btn = $('button[type=submit]', form);
      if (btn.disabled) return;
      alert.textContent = '';
      btn.disabled = true;
      try { await fn(); } catch (err) { alert.textContent = err.message; } finally { btn.disabled = false; }
    });
    return form;
  }
  const submitButton = text => h('button', { type: 'submit', class: 'button primary', text });
  function section(title, content) {
    return h('section', { class: 'collection' }, h('h2', { text: title }), content);
  }
  function songs(tracks) {
    if (!tracks.length) return empty('Keine passenden Titel.');
    const ids = remember(tracks).map(t => t.id);
    return trackTable(tracks, { play: i => playQueue(ids, i) });
  }
  async function viewStart() {
    const [data, { state }] = await Promise.all([api('/api/home'), api('/api/handoff')]);
    const nodes = [head('Hallo, ' + currentUser, 'Deine Musik', linkTo('#/mixe', 'Intelligente Mixe'),
      linkTo('#/rueckblick', 'Rückblick'))];
    let track = null;
    if (state) {
      const tid = state.track_ids[state.index];
      await ensureTracks([tid]);
      track = cache.get(tid);
    }
    const featured = track || data.recent[0] || data.newest[0];
    if (!featured) return [...nodes, empty('Noch keine Musik. Sobald der Server Titel gefunden hat, erscheinen sie hier.')];
    remember([featured]);
    const resume = action(track ? 'Weiterhören' : 'Abspielen', async () => {
      if (!track) return playQueue((data.recent.length ? data.recent : data.newest).map(t => t.id));
      const latest = (await api('/api/handoff')).state;
      if (!latest || latest.track_ids[latest.index] !== track.id) {
        toast('Die Wiedergabe hat sich geändert. Prüfe den neuen Titel.');
        return route();
      }
      if (isServer()) return serverPlay(latest.track_ids, latest.index, latest.position_ms, false);
      await loadBrowser(latest.index, latest.position_ms, true, { queue: latest.track_ids, order: null });
    }, { primary: true, iconName: 'play' });
    resume.classList.add('start-play');
    nodes.push(h('section', { class: 'feature' },
      h('div', { class: 'artwork' }, cover(featured.cover_url, featured.id)),
      h('div', { class: 'feature-copy' },
        h('p', { class: 'eyebrow', text: track ? state.device + ' · ' + fmt(state.position_ms) + ' / ' + fmt(track.duration_ms)
          : data.recent.length ? 'Zuletzt gespielt' : 'Neu in deiner Sammlung' }),
        h('h2', { text: featured.title }), h('p', { text: featured.artist }), resume)));
    if (data.recent.length) nodes.push(section('Zuletzt gehört', songs(data.recent.slice(0, 5))));
    if (data.albums.length) nodes.push(section('Lieblingsalben', shelf(data.albums)));
    nodes.push(section('Neu hinzugefügt', songs(data.newest)));
    return nodes;
  }

  function choices(id, values, selected) {
    const el = h('select', { id }, values.map(([value, text]) => h('option', { value, text })));
    if (selected !== undefined) el.value = String(selected);
    return el;
  }

  async function viewMixes(mid) {
    const { items } = await api('/api/mixes');
    const chosen = items.find(m => m.id === mid);
    const mode = choices('mix-mode', [['random', 'Zufällig'], ['unplayed', 'Noch nie gehört'],
      ['recent', 'Zuletzt gehört'], ['frequent', 'Oft gehört']], chosen?.mode);
    const year = h('input', { type: 'number', min: 1, max: 9999, placeholder: 'Alle', value: chosen?.year });
    const genre = h('input', { maxlength: 150, placeholder: 'Alle', value: chosen?.genre });
    const name = h('input', { id: 'mix-name', required: true, maxlength: 100, placeholder: 'Mein Mix' });
    const result = h('div', { 'aria-live': 'polite' });
    const rule = () => ({ mode: mode.value, ...(year.value ? { year: Number(year.value) } : {}),
      ...(genre.value.trim() ? { genre: genre.value.trim() } : {}) });
    let generation = 0;
    async function refresh() {
      const seq = ++generation;
      const selection = (await api('/api/mix?' + new URLSearchParams(rule()))).items;
      if (generation !== seq) return;
      result.replaceChildren(h('div', { class: 'actions' }, selection.length ?
        libraryActions(selection.map(t => t.id)) : null), songs(selection));
    }
    const form = submitForm(h('form', { class: 'panel' },
      h('div', { class: 'fields' }, field('Auswahl', mode), field('Jahr', year), field('Genre', genre),
        action('Anzeigen', refresh)),
      h('div', { class: 'fields' }, field('Als neuen Mix speichern', name), submitButton('Mix speichern'))),
    async () => {
      const saved = await api('/api/mixes', { method: 'POST', body: { ...rule(), name: name.value } });
      location.hash = '#/mixe/' + saved.id;
    });
    await refresh();
    return [head(chosen?.name || 'Intelligente Mixe', 'Bis zu 100 Titel. Die Auswahl wird bei jedem Öffnen neu berechnet.'),
      h('div', { class: 'actions mix-list' }, items.map(m => h('a', { class: 'button saved-mix',
        href: '#/mixe/' + m.id, text: m.name, 'aria-current': m.id === mid ? 'true' : null })),
      chosen && action('Mix löschen', async () => {
        if (!confirm('Mix „' + chosen.name + '“ löschen?')) return;
        await api('/api/mixes/' + mid, { method: 'DELETE' });
        location.hash = '#/mixe';
      }, { danger: true })), form, result];
  }

  async function viewStats(arg) {
    const period = /^\d{4}(-(0[1-9]|1[0-2]))?$/.test(arg) ? arg : new Date().toISOString().slice(0, 7);
    const stats = await api('/api/stats?period=' + period);
    const month = h('input', { type: 'month', value: period.length === 4 ? period + '-01' : period,
      min: '1900-01', max: '9999-12' });
    month.onchange = () => { if (month.value) location.hash = '#/rueckblick/' + month.value; };
    const metrics = [[stats.plays, 'Wiedergaben'], [stats.tracks, 'Verschiedene Titel'], [stats.minutes, 'Minuten¹']];
    return [head('Dein Rückblick', period, field('Monat', month),
      linkTo('#/rueckblick/' + period.slice(0, 4), 'Ganzes Jahr')),
    h('div', { class: 'metrics' }, metrics.map(([n, label]) => h('div', null, h('strong', { text: n }), label))),
    h('p', { class: 'note', text: '¹ Geschätzt aus der Länge gestarteter Titel. Es zählen gemeldete Wiedergaben in UTC.' }),
    section('Deine Top-Titel', songs(stats.top))];
  }

  function editTrack(t) {
    const title = h('input', { required: true, value: t.title, maxlength: 512 });
    const artist = h('input', { required: true, value: t.artist, maxlength: 512 });
    const album = h('input', { required: true, value: t.album, maxlength: 512 });
    const year = h('input', { type: 'number', min: 1, max: 9999, value: t.year });
    const genre = h('input', { value: t.genre, maxlength: 150 });
    const file = h('input', { type: 'file', accept: 'image/jpeg,image/png,image/webp' });
    async function update(method, body) {
      const saved = await api('/api/admin/tracks/' + t.id, { method, body });
      remember([saved]);
      closeDialog();
      renderPlayer();
      await route({ quiet: true });
    }
    const reset = action('Original anzeigen', () => {
      if (confirm('Alle Änderungen an diesem Titel und seinem Cover zurücksetzen?')) return update('DELETE');
    }, { danger: true });
    const form = submitForm(h('form', null, field('Titel', title), field('Interpret', artist), field('Album', album),
      h('div', { class: 'fields' }, field('Jahr', year), field('Genre', genre)), field('Neues Cover bis 4 MB', file),
      h('p', { class: 'note', text: 'Änderungen gelten im ORA-Katalog für alle Konten. Die Audiodatei bleibt unverändert.' }),
      h('div', { class: 'dialog-actions' }, reset, submitButton('Speichern'))), async () => {
      const body = { title: title.value, artist: artist.value, album: album.value, genre: genre.value,
        year: year.value ? Number(year.value) : null };
      if (file.files.length) {
        if (file.files[0].size > 4194304) throw Error('Das Cover ist zu groß.');
        const reader = new FileReader();
        body.cover = await new Promise((resolve, reject) => {
          reader.onload = () => resolve(reader.result.split(',')[1]);
          reader.onerror = () => reject(Error('Bild nicht lesbar.'));
          reader.readAsDataURL(file.files[0]);
        });
      }
      if (form.isConnected && dialog.open) await update('PUT', body);
    });
    openDialog('Titel bearbeiten', form);
  }

  async function viewCare() {
    const base = '/api/admin/';
    const [users, backups] = await Promise.all([api(base+'users'), api(base+'backups')]);
    function resetUser(username) {
      const input = h('input', { type: 'password', required: true, minlength: 8, maxlength: 4096,
        autocomplete: 'new-password' });
      const form = submitForm(h('form', null, field('Neues Passwort ab 8 Zeichen', input),
        h('p', { text: 'Das beendet alle Sitzungen von ' + username + '.' }), submitButton('Passwort setzen')),
      async () => {
        await api(base+'users/'+encodeURIComponent(username), { method: 'PATCH', body: { password: input.value } });
        input.value = '';
        if (form.isConnected) closeDialog();
        toast('Passwort für ' + username + ' geändert.');
      });
      openDialog('Passwort für ' + username, form);
      dialog.addEventListener('close', () => { input.value = ''; }, { once: true });
    }
    const user = h('input', { id: 'new-user', required: true, maxlength: 48, autocomplete: 'off' });
    const pass = h('input', { id: 'new-pass', required: true, type: 'password', minlength: 8, autocomplete: 'new-password' });
    const account = submitForm(h('form', { class: 'panel' }, h('h2', { text: 'Hörerkonten' }),
      h('p', { text: 'Hörer teilen die Bibliothek. Listen und Verlauf bleiben privat. Server und Downloads verwaltest du.' }),
      field('Name aus Buchstaben (A–Z), Ziffern, Punkt, - oder _', user), field('Passwort ab 8 Zeichen', pass),
      submitButton('Konto anlegen'), h('ul', { class: 'sessions', id: 'account-list' }, users.items.map(u =>
        h('li', null, h('strong', { text: u.username }),
          action('Passwort setzen', () => resetUser(u.username), { small: true }), action(u.enabled ? 'Sperren' : 'Freigeben', async () => {
          if (u.enabled && !confirm('Alle Sitzungen von ' + u.username + ' beenden und Konto sperren?')) return;
          await api(base+'users/'+encodeURIComponent(u.username), { method: 'PATCH', body: { enabled: !u.enabled } });
          await route({ quiet: true });
        }, { small: true, danger: u.enabled }))))), async () => {
      await api(base+'users', { method: 'POST', body: { username: user.value, password: pass.value } });
      pass.value = '';
      await formRefresh();
    });
    const formRefresh = () => route();
    const backup = h('div', { class: 'panel' }, h('h2', { text: 'Sicherungen' }),
      h('p', { text: 'Alle Playlists, Mixe, Favoriten und Servereinstellungen. ORA behält je sieben tägliche, manuelle und vor einer Wiederherstellung erstellte Kopien.' }),
      action('Jetzt sichern', async () => { await api(base+'backups', { method: 'POST' }); await formRefresh(); }, { primary: true }),
      h('ul', { class: 'sessions' }, backups.items.map(({ id }) =>
        h('li', null, h('div', null, id.slice(0, 10) + ' · ' + id.slice(11, 13) + ':' + id.slice(13, 15) + ' UTC',
          h('p', { class: 'note', text: id.endsWith('auto') ? 'Täglich' : id.endsWith('manual') ? 'Manuell' : 'Vor Wiederherstellung' })),
        action('Einspielen', async () => {
          if (!confirm('Listen, Favoriten und Einstellungen ALLER Konten durch diesen Stand ersetzen? Der aktuelle Stand wird vorher gesichert.')) return;
          await api(base+'backups/'+id+'/restore', { method: 'POST', body: { confirm: true } });
          location.reload();
        }, { small: true })))));
    const results = h('div', { 'aria-live': 'polite' });
    const run = action('Diagnose starten', async () => {
      const data = await api(base+'diagnostics');
      const labels = { data: 'Daten', music: 'Musik' };
      const disk = Object.entries(data.storage).map(([k, v]) => labels[k] + ' · ' +
        (v ? (v.free / 1073741824).toFixed(1) + ' GiB frei' : 'nicht erreichbar'));
      function batch(list, render) {
        const output = h('div', null);
        const more = action('Weitere anzeigen', nextBatch, { small: true });
        let index = 0;
        function nextBatch() {
          more.remove();
          for (const item of list.slice(index, index + 50)) output.append(render(item));
          index += 50;
          if (index < list.length) output.append(more);
        }
        nextBatch();
        return output;
      }
      const files = list => batch(list, t => h('div', null,
        action(t.path, async () => editTrack(await api('/api/tracks/' + t.id)), { small: true })));
      results.replaceChildren(h('p', { text: 'Datenbank · ' + data.database }), ...disk.map(text => h('p', { text })),
        h('details', null, h('summary', { text: data.errors.length + ' nicht lesbare Audiodateien' }),
          batch(data.errors, text => h('p', { text }))),
        h('details', null, h('summary', { text: data.missing_covers + ' Titel ohne Cover' }), files(data.missing)),
        h('details', null, h('summary', { text: data.duplicates.length + ' mögliche Duplikatgruppen' }),
          h('p', { text: 'Titel, Interpret und Laufzeit stimmen überein. Es wird nichts gelöscht.' }),
          batch(data.duplicates, group => h('div', { class: 'duplicate-set' }, files(group)))));
    });
    return [head('Bibliothek & Konten', null, linkTo('#/verwaltung', 'Verwaltung')),
      h('div', { class: 'panels care' }, h('div', null, account,
        h('div', { class: 'panel' }, h('h2', { text: 'Selbstdiagnose' }), run, results)), backup)];
  }

  async function viewAdmin() {
    const [info, library, settings, sessions, appRelease, subsonic] = await Promise.all([
      api('/api/info'), api('/api/library/status'), isAdmin ? api('/api/settings') : {}, api('/api/auth/sessions'),
      api('/api/app/latest').catch((err) => { if (err.status === 404) return null; throw err; }),
      !isAdmin ? null : api('/api/subsonic').catch((err) => { if (err.status === 404) return null; throw err; }),
    ]);
    P.serverAvailable = isAdmin && info.server_speaker.available;
    P.serverReason = info.server_speaker.reason;
    updateTargetOption();

    /* Bibliothek */
    const libraryPanel = h('div', { class: 'panel' });
    const renderLibrary = (st) => {
      const scanButton = button(st.scanning ? 'Scan läuft …' : 'Jetzt neu scannen', null, { primary: true });
      scanButton.disabled = st.scanning;
      scanButton.addEventListener('click', async () => {
        scanButton.disabled = true;
        scanButton.textContent = 'Scan läuft …';
        try {
          const result = await api('/api/library/rescan', { method: 'POST' });
          toast(`Scan fertig: ${result.added} neu, ${result.updated} geändert, ${result.removed} entfernt (${(result.duration_ms / 1000).toFixed(1)} s).`);
          renderLibrary(await api('/api/library/status'));
        } catch (err) {
          fail(err);
          if (scanButton.isConnected) { scanButton.disabled = false; scanButton.textContent = 'Jetzt neu scannen'; }
        }
      });
      const interval = h('select', { id: 'scan-interval' });
      const steps = SCAN_STEPS.slice();
      if (!steps.some(([s]) => s === settings.scan_interval)) steps.push([settings.scan_interval, `alle ${settings.scan_interval} Sekunden`]);
      for (const [seconds, label] of steps) interval.append(h('option', { value: String(seconds), text: label }));
      interval.value = String(settings.scan_interval);
      interval.addEventListener('change', async () => {
        try {
          const saved = await api('/api/settings', { method: 'PUT', body: { scan_interval: Number(interval.value) } });
          settings.scan_interval = saved.scan_interval;
          toast('Scan-Intervall gespeichert.');
        } catch (err) { fail(err); interval.value = String(settings.scan_interval); }
      });
      libraryPanel.replaceChildren(
        h('h2', { text: 'Bibliothek' }),
        h('div', { class: 'stats' },
          h('div', null, h('div', { class: 'big', text: st.total_tracks.toLocaleString('de-DE') }), h('div', { class: 'label', text: 'Titel' })),
          h('div', null, h('div', { class: 'big', text: st.total_albums.toLocaleString('de-DE') }), h('div', { class: 'label', text: 'Alben' }))),
        h('dl', { class: 'readout' },
          h('dt', { text: 'Musikordner' }),
          h('dd', null, h('span', { class: st.music_dir_readable ? 'lamp on' : 'lamp warn', text: st.music_dir_readable ? 'lesbar' : 'nicht lesbar' })),
          h('dt', { text: 'Live-Erkennung' }),
          h('dd', null, h('span', { class: st.watching ? 'lamp on' : 'lamp warn', text: st.watching ? 'aktiv – Änderungen erscheinen nach wenigen Sekunden' : 'aus – nur Intervall-Scan' })),
          h('dt', { text: 'Letzter Scan' }), h('dd', { text: fmtDate(st.last_scan_at) })),
        h('label', { for: 'scan-interval', text: st.watching ? 'Zusätzlich regelmäßig scannen (Rückfall)' : 'Automatisch scannen' }), interval,
        scanButton);
    };
    renderLibrary(library);

    /* Server-Lautsprecher */
    const speaker = info.server_speaker;
    const serverVolume = h('input', { id: 'server-volume', class: 'range', type: 'range', min: '0', max: '100', step: '1', value: String(settings.server_volume ?? 70) });
    serverVolume.disabled = !speaker.available;
    setFill(serverVolume);
    serverVolume.addEventListener('input', () => setFill(serverVolume));
    serverVolume.addEventListener('change', async () => {
      try {
        await api('/api/settings', { method: 'PUT', body: { server_volume: Number(serverVolume.value) } });
        if (isServer()) poll();
        toast(`Lautstärke des Server-Lautsprechers: ${serverVolume.value} %`);
      } catch (err) { fail(err); }
    });
    const speakerPanel = h('div', { class: 'panel' },
      h('h2', { text: 'Server-Lautsprecher' }),
      h('dl', { class: 'readout' },
        h('dt', { text: 'Status' }),
        h('dd', null, h('span', { class: speaker.available ? 'lamp on' : 'lamp warn', text: speaker.available ? 'bereit' : 'nicht verfügbar' }))),
      speaker.reason ? h('p', { class: 'note', text: speaker.reason }) : null,
      h('label', { for: 'server-volume', text: 'Lautstärke' }), serverVolume,
      h('p', { class: 'note', text: 'Wähle unten in der Wiedergabeleiste „Server-Lautsprecher“, um Musik direkt über den Server abzuspielen.' }));

    /* Lautstärke-Ausgleich */
    const loud = library.loudness || { enabled: false, analyzed: 0, pending: 0 };
    const normServer = h('input', { id: 'norm-server', type: 'checkbox', checked: settings.normalize !== false });
    normServer.addEventListener('change', async () => {
      normServer.disabled = true;
      try {
        const saved = await api('/api/settings', { method: 'PUT', body: { normalize: normServer.checked } });
        settings.normalize = saved.normalize;
        toast(saved.normalize ? 'Server-Lautsprecher gleicht die Lautstärke ab dem nächsten Titel aus.' : 'Lautstärke-Ausgleich am Server-Lautsprecher ist aus.');
      } catch (err) { fail(err); normServer.checked = settings.normalize !== false; } finally { normServer.disabled = false; }
    });
    const normBrowser = h('input', { id: 'norm-browser', type: 'checkbox', checked: normalizeBrowser });
    normBrowser.addEventListener('change', () => {
      normalizeBrowser = normBrowser.checked;
      try { localStorage.setItem(NORMALIZE_KEY, normalizeBrowser ? '1' : '0'); } catch { /* privater Modus */ }
      applyVolume();
    });
    const loudnessPanel = h('div', { class: 'panel' },
      h('h2', { text: 'Lautstärke-Ausgleich' }),
      h('dl', { class: 'readout' },
        h('dt', { text: 'Messung' }),
        h('dd', null, h('span', { class: loud.enabled ? 'lamp on' : 'lamp warn', text: loud.enabled ? (loud.pending ? 'läuft' : 'fertig') : 'aus' })),
        h('dt', { text: 'Gemessen' }), h('dd', { text: loud.analyzed.toLocaleString('de-DE') + ' Titel' }),
        loud.pending ? [h('dt', { text: 'Ausstehend' }), h('dd', { text: loud.pending.toLocaleString('de-DE') + ' Titel' })] : null),
      h('label', { class: 'check', for: 'norm-server' }, normServer, h('span', { text: 'Server-Lautsprecher' })),
      h('label', { class: 'check', for: 'norm-browser' }, normBrowser, h('span', { text: 'Dieser Browser' })),
      h('p', { class: 'note', text: 'Alle Titel klingen etwa gleich laut (Ziel −14 LUFS). Vorhandene ReplayGain-Tags werden genutzt, sonst misst der Server im Hintergrund. Die Android-App hat einen eigenen Schalter in ihren Einstellungen.' }));

    const quality = h('select', { id: 'browser-bitrate', 'aria-describedby': 'bitrate-hint' },
      BITRATES.map((rate) => h('option', { value: rate, selected: browserBitrate === rate,
        text: rate ? `${rate} kbit/s · etwa ${Math.round(rate * 0.45)} MB pro Stunde` : 'Originalqualität' })));
    quality.addEventListener('change', () => {
      browserBitrate = Number(quality.value);
      try { localStorage.setItem(BITRATE_KEY, String(browserBitrate)); } catch { /* privater Modus */ }
      toast('Die neue Qualität gilt ab dem nächsten Titel.');
    });
    const qualityPanel = h('div', { class: 'panel' },
      h('h2', { text: 'Datensparmodus' }),
      h('label', { for: 'browser-bitrate', text: 'Musikqualität in diesem Browser' }), quality,
      h('p', { class: 'note', id: 'bitrate-hint', text: 'Für unterwegs kannst du Musik als MP3 streamen. Die Einstellung gilt ab dem nächsten Titel und nur in diesem Browser. Die Originaldateien bleiben unverändert.' }));

    /* iPhone & Subsonic */
    const subsonicPanel = h('div', { class: 'panel' });
    const copy = (text, what) => async () => {
      try { await navigator.clipboard.writeText(text); toast(`${what} kopiert.`); } catch { toast('Kopieren geht hier nicht – bitte von Hand markieren.', true); }
    };
    const renderSubsonic = (sub) => {
      if (!sub || !sub.available) {
        subsonicPanel.replaceChildren(h('h2', { text: 'iPhone & Subsonic' }),
          h('p', { class: 'note', text: 'Die Subsonic-Schnittstelle ist auf diesem Server abgeschaltet (ORA_SUBSONIC=off).' }));
        return;
      }
      const toggle = h('input', { id: 'subsonic-on', type: 'checkbox', checked: sub.enabled });
      toggle.addEventListener('change', async () => {
        toggle.disabled = true;
        try {
          const next = await api('/api/subsonic', { method: 'PUT', body: { enabled: toggle.checked } });
          toast(next.enabled ? 'Subsonic-Zugang ist eingeschaltet.' : 'Subsonic-Zugang ist ausgeschaltet.');
          renderSubsonic(next);
        } catch (err) { fail(err); toggle.checked = sub.enabled; toggle.disabled = false; }
      });
      const address = location.origin;
      const renew = button('Neues Passwort', null, { small: true });
      renew.addEventListener('click', busy(renew, async () => {
        if (!confirm('Neues Subsonic-Passwort erzeugen? Angemeldete iPhone-Apps müssen es danach neu bekommen.')) return;
        renderSubsonic(await api('/api/subsonic/password', { method: 'POST' }));
        toast('Neues Subsonic-Passwort erzeugt.');
      }));
      subsonicPanel.replaceChildren();
      append(subsonicPanel, [
        h('h2', { text: 'iPhone & Subsonic' }),
        h('label', { class: 'check', for: 'subsonic-on' }, toggle, h('span', { text: 'Zugang für Subsonic-Apps erlauben' })),
        sub.enabled
          ? [h('dl', { class: 'readout' },
              h('dt', { text: 'Server' }), h('dd', null, h('code', { text: address })),
              h('dt', { text: 'Benutzer' }), h('dd', null, h('code', { text: sub.username })),
              h('dt', { text: 'Passwort' }), h('dd', null, h('code', { text: sub.password }))),
            h('div', { class: 'actions' },
              button('Adresse kopieren', copy(address, 'Adresse'), { small: true }),
              button('Passwort kopieren', copy(sub.password, 'Passwort'), { small: true }),
              renew)]
          : null,
        h('p', { class: 'note', text: 'Fürs iPhone und CarPlay: Installiere „Amperfy“ aus dem App Store, wähle „Subsonic“ und trage Server, Benutzer und dieses Passwort ein. Es ist ein eigenes Passwort nur für Subsonic-Apps – dein Anmeldepasswort bleibt geheim. Von unterwegs muss der Server über HTTPS erreichbar sein.' })]);
    };
    renderSubsonic(subsonic);

    /* Server */
    const serverPanel = h('div', { class: 'panel' },
      h('h2', { text: 'Server' }),
      h('dl', { class: 'readout' },
        h('dt', { text: 'Programm' }), h('dd', { text: info.name }),
        h('dt', { text: 'Version' }), h('dd', { text: info.version }),
        h('dt', { text: 'Angemeldet als' }), h('dd', { text: currentUser || '–' })));

    /* Android-App (Updates ueber den Server) */
    const appPanel = h('div', { class: 'panel' },
      h('h2', { text: 'Android-App' }),
      appRelease
        ? [h('dl', { class: 'readout' },
            h('dt', { text: 'Aktuelle Version' }), h('dd', { text: appRelease.version_name }),
            h('dt', { text: 'Größe' }), h('dd', { text: `${(appRelease.size / 1048576).toFixed(1).replace('.', ',')} MB` })),
          h('div', { class: 'actions' },
            h('a', { class: 'button primary', href: '/api/app/apk', download: `ORA-Music-${appRelease.version_name}.apk` },
              icon('download'), 'APK herunterladen')),
          h('p', { class: 'note', text: 'Die installierte App meldet neue Versionen selbst und aktualisiert sich mit einem Tipp. Die APK hier brauchst du nur für die Erstinstallation.' })]
        : h('p', { class: 'note', text: 'Dieser Server bietet keine App-Version an. Im fertigen Image ist die aktuelle APK enthalten.' }));

    /* Passwort */
    const pwError = h('p', { class: 'form-error', role: 'alert' });
    const pwForm = h('form', { class: 'panel', novalidate: true },
      h('h2', { text: 'Passwort ändern' }),
      h('label', { for: 'pw-current', text: 'Aktuelles Passwort' }),
      h('input', { id: 'pw-current', type: 'password', autocomplete: 'current-password', required: true }),
      h('label', { for: 'pw-new', text: 'Neues Passwort (mindestens 8 Zeichen)' }),
      h('input', { id: 'pw-new', type: 'password', autocomplete: 'new-password', minlength: '8', required: true }),
      h('label', { for: 'pw-repeat', text: 'Neues Passwort wiederholen' }),
      h('input', { id: 'pw-repeat', type: 'password', autocomplete: 'new-password', required: true }),
      pwError,
      h('button', { class: 'button primary', type: 'submit', text: 'Passwort speichern' }),
      h('p', { class: 'note', text: 'Danach werden alle anderen Geräte abgemeldet. Das neue Passwort bleibt auch nach einem Neustart gültig – solange du ORA_ADMIN_PASSWORD im Container nicht auf einen neuen Wert setzt.' }));
    pwForm.addEventListener('submit', async (event) => {
      event.preventDefault();
      const current = $('#pw-current', pwForm).value;
      const fresh = $('#pw-new', pwForm).value;
      const repeat = $('#pw-repeat', pwForm).value;
      pwError.textContent = '';
      if (fresh.length < 8) { pwError.textContent = 'Das neue Passwort braucht mindestens 8 Zeichen.'; return; }
      if (fresh !== repeat) { pwError.textContent = 'Die beiden neuen Passwörter stimmen nicht überein.'; return; }
      const submit = $('button[type=submit]', pwForm);
      submit.disabled = true;
      try {
        await api('/api/auth/password', { method: 'POST', body: { current_password: current, new_password: fresh } });
        pwForm.reset();
        toast('Passwort geändert. Alle anderen Geräte wurden abgemeldet.');
        renderSessions(await api('/api/auth/sessions'));
      } catch (err) {
        if (err.status !== 401) pwError.textContent = err.message;
      } finally { submit.disabled = false; }
    });

    /* Sitzungen */
    const sessionsPanel = h('div', { class: 'panel' });
    function renderSessions(data) {
      const others = data.items.filter((s) => !s.current);
      const list = h('ul', { class: 'sessions' }, data.items.map((s) => {
        const logout = button(s.current ? 'Abmelden' : 'Abmelden', null, { small: true, danger: true });
        logout.addEventListener('click', busy(logout, async () => {
          if (s.current) { await logoutSelf(); return; }
          await api('/api/auth/sessions/' + encodeURIComponent(s.id), { method: 'DELETE' });
          toast(`„${s.device_name || 'Gerät'}“ ist abgemeldet.`);
          renderSessions(await api('/api/auth/sessions'));
        }));
        return h('li', null,
          h('div', null,
            h('div', { class: 'what' }, s.device_name || (s.kind === 'web' ? 'Browser' : 'App'),
              s.current ? h('span', { class: 'badge', text: 'dieses Gerät' }) : null),
            h('div', { class: 'when', text: `${s.kind === 'web' ? 'Weboberfläche' : 'App'}, zuletzt aktiv ${fmtDate(s.last_used || s.created_at)}` })),
          logout);
      }));
      const revokeAll = button('Alle anderen abmelden', null, { danger: true });
      revokeAll.disabled = !others.length;
      revokeAll.addEventListener('click', busy(revokeAll, async () => {
        await api('/api/auth/sessions', { method: 'DELETE' });
        toast('Alle anderen Geräte sind abgemeldet.');
        renderSessions(await api('/api/auth/sessions'));
      }));
      sessionsPanel.replaceChildren(h('h2', { text: 'Angemeldete Geräte' }), list, h('div', { class: 'actions' }, revokeAll));
    }
    renderSessions(sessions);
    if (!isAdmin) {
      $('.note', pwForm).textContent = 'Danach werden alle anderen Geräte abgemeldet.';
      return [head('Mein Konto', currentUser, button('Abmelden', logoutSelf)),
        h('div', { class: 'panels' }, qualityPanel, appPanel, pwForm, sessionsPanel)];
    }

    return [
      head('Verwaltung', 'Bibliothek, Wiedergabe und Zugänge deines ORA-Music-Servers.',
        linkTo('#/pflege', 'Bibliothek & Konten'), button('Abmelden', logoutSelf)),
      h('div', { class: 'panels' }, libraryPanel, speakerPanel, loudnessPanel, qualityPanel, subsonicPanel, serverPanel, appPanel, pwForm, sessionsPanel),
    ];
  }

  /* ---------- Downloads (YouTube) ---------- */

  const DL_FORMATS = [
    ['original', 'Original – beste Qualität (Opus oder M4A, ohne Umwandlung)'],
    ['m4a', 'M4A/AAC – sehr kompatibel'],
    ['mp3', 'MP3 – für alte Geräte (wird umgewandelt)'],
  ];
  const DL_STATUS = {
    queued: ['wartet', ''], running: ['lädt', 'on'], canceling: ['bricht ab', 'warn'],
    canceled: ['abgebrochen', ''], done: ['fertig', 'on'], failed: ['fehlgeschlagen', 'warn'],
  };
  const dlActive = (job) => ['queued', 'running', 'canceling'].includes(job.status);

  /* Welche Art Link? only = reine Playlist, optional = Video aus einer Playlist, no = einzelnes Video */
  function playlistKind(raw) {
    let url;
    try { url = new URL(raw.trim()); } catch { return 'no'; }
    const list = url.searchParams.get('list');
    if (!list) return 'no';
    return url.pathname.replace(/\/+$/, '') === '/playlist' ? 'only' : 'optional';
  }

  async function viewDownloads() {
    let data = await api('/api/downloads');
    let saved = {};
    try { saved = JSON.parse(localStorage.getItem('ora.dl') || '{}') || {}; } catch { /* nichts gespeichert */ }

    const urlInput = h('input', { id: 'dl-url', type: 'url', inputmode: 'url', autocomplete: 'off', spellcheck: 'false',
      placeholder: 'https://www.youtube.com/watch?v=… oder …/playlist?list=…', required: true });

    /* Was laden: nur das eine Lied oder die ganze Playlist */
    const modeSingle = h('input', { type: 'radio', name: 'dl-mode', id: 'dl-mode-single', value: 'single' });
    const modeList = h('input', { type: 'radio', name: 'dl-mode', id: 'dl-mode-list', value: 'list' });
    const modeHint = h('p', { class: 'note dl-hint' });
    const modeBox = h('div', { class: 'seg', role: 'radiogroup', 'aria-labelledby': 'dl-mode-l' },
      h('label', { for: 'dl-mode-single' }, modeSingle, h('span', null, icon('note'), 'Nur dieses Lied')),
      h('label', { for: 'dl-mode-list' }, modeList, h('span', null, icon('queue'), 'Ganze Playlist')));
    let wanted = saved.mode === 'list' ? 'list' : 'single'; // Wahl der Person, gilt wieder, sobald der Link beides erlaubt

    /* Ordner: vorhandenen wählen, optional darin einen neuen anlegen */
    const folderSelect = h('select', { id: 'dl-folder' });
    const newBtn = h('button', { class: 'button small', type: 'button' }, icon('folder-plus'), 'Neuer Ordner');
    const newInput = h('input', { id: 'dl-new', type: 'text', autocomplete: 'off', maxlength: '120', placeholder: 'z. B. YouTube oder Sommer 2026' });
    const newCancel = h('button', { class: 'button small', type: 'button', 'aria-label': 'Neuen Ordner verwerfen', title: 'Verwerfen' }, icon('remove'));
    const newLabel = h('label', { for: 'dl-new' });
    const newRow = h('div', { class: 'dl-new', hidden: true }, newLabel, h('div', { class: 'dl-row' }, newInput, newCancel));
    const subfolder = h('input', { id: 'dl-sub', type: 'checkbox', checked: saved.subfolder !== false });
    const subRow = h('label', { class: 'check', for: 'dl-sub', hidden: true }, subfolder, h('span', { text: 'Eigener Unterordner mit dem Namen der Playlist' }));
    const format = h('select', { id: 'dl-format' }, DL_FORMATS.map(([value, text]) => h('option', { value, text })));
    format.value = DL_FORMATS.some(([v]) => v === saved.format) ? saved.format : 'original';
    const formError = h('p', { class: 'form-error', role: 'alert' });
    const target = h('p', { class: 'note dl-target' });
    const submit = h('button', { class: 'button primary', type: 'submit' }, icon('download'), 'Herunterladen');

    const clean = (v) => v.trim().replace(/\\/g, '/').split('/').map((x) => x.trim()).filter(Boolean).join('/');
    const folderName = (f) => (f ? f.split('/').join(' › ') : 'Musik (Hauptordner)');
    let chosenFolder = typeof saved.folder === 'string' ? clean(saved.folder) : '';
    function fillFolders() {
      const list = [...new Set(['', ...data.folders, chosenFolder])].sort((a, b) => (a === '' ? -1 : b === '' ? 1 : a.localeCompare(b, 'de')));
      folderSelect.replaceChildren(...list.map((f) => h('option', { value: f, text: f ? ' '.repeat(f.split('/').length - 1) + f.split('/').pop() : folderName('') })));
      folderSelect.value = chosenFolder;
    }
    function targetFolder() {
      const extra = newRow.hidden ? '' : clean(newInput.value);
      return [folderSelect.value, extra].filter(Boolean).join('/');
    }

    function isPlaylist() { return modeList.checked; }
    function updateForm() {
      const kind = playlistKind(urlInput.value);
      modeSingle.disabled = kind === 'only';
      modeList.disabled = kind === 'no';
      if (kind === 'only') modeList.checked = true;
      else if (kind === 'no') modeSingle.checked = true;
      else (wanted === 'list' ? modeList : modeSingle).checked = true;
      modeHint.textContent = !urlInput.value.trim() ? 'Bei einem Lied aus einer Playlist (Link mit „&list=“) kannst du wählen, ob nur das Lied oder die ganze Playlist geladen wird.'
        : kind === 'only' ? 'Das ist ein Playlist-Link – es werden alle Titel geladen.'
        : kind === 'no' ? 'Der Link enthält keine Playlist – es wird nur dieses Lied geladen.'
        : 'Der Link gehört zu einer Playlist – wähle, was du laden willst.';
      subRow.hidden = !isPlaylist();
      newLabel.textContent = 'Neuer Ordner in „' + folderName(folderSelect.value) + '“';
      const parts = ['Musik', ...targetFolder().split('/').filter(Boolean), isPlaylist() && subfolder.checked ? '‹Playlist-Name›' : null].filter(Boolean);
      target.textContent = 'Ziel: ' + parts.join(' › ') + (isPlaylist() ? '' : ' › ‹Interpret – Titel›');
    }
    function showNew(on) {
      newRow.hidden = !on;
      newBtn.hidden = on;
      if (on) newInput.focus(); else { newInput.value = ''; newBtn.focus(); }
      updateForm();
    }
    newBtn.addEventListener('click', () => showNew(true));
    newCancel.addEventListener('click', () => showNew(false));
    newInput.addEventListener('keydown', (event) => { if (event.key === 'Escape') showNew(false); });
    folderSelect.addEventListener('change', () => { chosenFolder = folderSelect.value; updateForm(); });
    for (const el of [urlInput, newInput]) el.addEventListener('input', updateForm);
    for (const el of [modeSingle, modeList]) el.addEventListener('change', () => { wanted = modeList.checked ? 'list' : 'single'; updateForm(); });
    subfolder.addEventListener('change', updateForm);

    const form = h('form', { class: 'panel dl-form', novalidate: true },
      h('h2', { text: 'Von YouTube laden' }),
      h('label', { for: 'dl-url', text: 'Link zu Lied oder Playlist' }), urlInput,
      h('p', { class: 'field-label', id: 'dl-mode-l', text: 'Was laden?' }), modeBox, modeHint,
      h('label', { for: 'dl-folder', text: 'Ordner' }),
      h('div', { class: 'dl-row' }, folderSelect, newBtn), newRow, subRow,
      h('label', { for: 'dl-format', text: 'Format' }), format,
      target, formError, submit,
      h('p', { class: 'note', text: 'Lade nur Inhalte herunter, die du herunterladen darfst – etwa eigene Uploads, gemeinfreie Musik oder Titel mit passender Lizenz. Die Nutzungsbedingungen von YouTube und das Urheberrecht gelten weiter.' }));

    form.addEventListener('submit', async (event) => {
      event.preventDefault();
      formError.textContent = '';
      const url = urlInput.value.trim();
      if (!url) { formError.textContent = 'Füge zuerst einen YouTube-Link ein.'; urlInput.focus(); return; }
      if (!newRow.hidden && !clean(newInput.value)) { formError.textContent = 'Gib dem neuen Ordner einen Namen – oder verwirf ihn.'; newInput.focus(); return; }
      const body = { url, folder: targetFolder(), format: format.value, subfolder: subfolder.checked, playlist: isPlaylist() };
      submit.disabled = true;
      try {
        const job = await api('/api/downloads', { method: 'POST', body });
        localStorage.setItem('ora.dl', JSON.stringify({ folder: body.folder, format: body.format, subfolder: body.subfolder, mode: wanted }));
        chosenFolder = body.folder;
        if (!newRow.hidden) { newRow.hidden = true; newBtn.hidden = false; newInput.value = ''; }
        urlInput.value = '';
        toast(job.playlist ? 'Playlist ist in der Warteschlange.' : 'Lied ist in der Warteschlange.');
        await refresh();
        urlInput.focus();
      } catch (err) {
        if (err.status !== 401) formError.textContent = err.message;
      } finally { submit.disabled = !data.available || !data.writable; }
    });

    const statusPanel = h('div', { class: 'panel' });
    const jobsPanel = h('div', { class: 'panel dl-jobs' });

    /* Kurzform eines Links, solange yt-dlp den Titel noch nicht kennt */
    function shortLink(raw) {
      try {
        const url = new URL(raw);
        const host = url.hostname.replace(/^(www|m|music)\./, '');
        const v = url.searchParams.get('v'), list = url.searchParams.get('list');
        return host + (v ? ' · Video ' + v : list ? ' · Playlist ' + list : url.pathname.length > 1 ? url.pathname : '');
      } catch { return raw; }
    }
    const jobTitle = (job) => (job.playlist ? job.playlist_title || job.title : job.title) || null;
    function jobFolder(job) {
      if (job.last_file && job.last_file.includes('/')) return job.last_file.slice(0, job.last_file.lastIndexOf('/'));
      return job.folder || '';
    }
    /* „gerade eben“, „vor 5 Min.“, „heute 15:02“, „gestern 21:04“, „4. Dez., 10:00“ */
    const clock = new Intl.DateTimeFormat('de-DE', { hour: '2-digit', minute: '2-digit' });
    const dayClock = new Intl.DateTimeFormat('de-DE', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
    function ago(iso) {
      const date = new Date(iso);
      if (!iso || Number.isNaN(date.getTime())) return null;
      const now = new Date();
      const sec = (now - date) / 1000;
      if (sec < 45) return 'gerade eben';
      if (sec < 3600) return `vor ${Math.max(1, Math.round(sec / 60))} Min.`;
      const day = (d) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
      const days = Math.round((day(now) - day(date)) / 86400000);
      if (days === 0) return 'heute ' + clock.format(date);
      if (days === 1) return 'gestern ' + clock.format(date);
      return dayClock.format(date);
    }
    const timeTag = (iso, prefix) => {
      const rel = ago(iso);
      return rel ? h('time', { datetime: iso, title: fmtDate(iso) }, icon('clock'), prefix + rel) : null;
    };
    async function drop(job) {
      await api('/api/downloads/' + encodeURIComponent(job.id), { method: 'DELETE' });
      await refresh();
    }
    const DL_ICON = { queued: 'clock', running: 'download', canceling: 'remove', done: 'check', failed: 'alert', canceled: 'remove' };
    const chip = (text, cls = '') => h('span', { class: 'dl-chip ' + cls, text });

    function jobLine(job, place) {
      const [label] = DL_STATUS[job.status] || [job.status];
      const active = dlActive(job);
      const pct = Math.round((job.progress || 0) * 100);
      const title = jobTitle(job);

      /* Titelzeile: Name oder – solange unbekannt – ein Hinweis plus Kurzlink */
      const what = h('div', { class: 'what' },
        h('span', { class: title ? 'dl-name' : 'dl-name pending',
          text: title || (active ? (job.playlist ? 'Playlist wird gelesen …' : 'Titel wird ermittelt …') : (job.playlist ? 'Unbekannte Playlist' : 'Unbekannter Titel')) }),
        job.playlist ? h('span', { class: 'badge', text: 'Playlist' }) : null);
      const link = title || !/^https?:\/\//i.test(job.url || '') ? null : h('a', { class: 'dl-url', href: job.url, target: '_blank', rel: 'noopener noreferrer', text: shortLink(job.url), title: job.url });

      /* Metazeile: Status · Format · Ziel · Zeit */
      const where = ['Musik', ...(job.folder ? job.folder.split('/') : [])].join(' › ') + (job.subfolder ? ' › ‹Playlist›' : '');
      const hasFiles = job.files || job.skipped;
      const folderChip = hasFiles
        ? h('a', { class: 'dl-chip dl-folder', href: folderHref(jobFolder(job)), title: 'Ordner öffnen' }, icon('folder'), ['Musik', ...jobFolder(job).split('/').filter(Boolean)].join(' › '))
        : h('span', { class: 'dl-chip dl-folder' }, icon('folder'), where);
      const statusText = job.status === 'queued' && place ? `wartet · Platz ${place}` : label;
      const meta = h('div', { class: 'dl-meta' },
        h('span', { class: 'dl-state', text: statusText }),
        chip((job.format || 'original').toUpperCase(), 'fmt'),
        folderChip,
        job.finished_at ? timeTag(job.finished_at, '') : timeTag(job.created_at, ''));

      /* Fortschritt nur bei laufenden Aufträgen */
      let progress = null;
      if (job.status === 'running' || job.status === 'canceling') {
        const fill = h('span');
        fill.style.width = `${pct}%`; /* per CSSOM, weil die CSP Inline-Styles sperrt */
        const step = job.playlist && job.items ? `Titel ${Math.min(Math.max(job.item || 0, 1), job.items)} von ${job.items}` : null;
        progress = h('div', { class: 'dl-progress' },
          h('div', { class: 'dl-progress-top' },
            h('span', { class: 'dl-step' }, step ? h('b', { text: step }) : null,
              job.playlist && job.title ? h('span', { class: 'dl-current', text: (step ? ' · ' : '') + job.title }) : null,
              !step && !job.playlist ? 'Lädt …' : null),
            h('span', { class: 'dl-pct', text: `${pct} %` })),
          h('div', { class: 'dl-bar', role: 'progressbar', 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': String(pct),
            'aria-label': 'Fortschritt ' + (title || 'Download') }, fill));
      }

      /* Zähler */
      const counts = [];
      if (job.files) counts.push(chip(plural(job.files, 'Datei', 'Dateien') + ' gespeichert', 'ok'));
      if (job.skipped) counts.push(chip(plural(job.skipped, 'Titel', 'Titel') + ' schon da', ''));
      if (job.status === 'canceled' && job.playlist && job.items > 1) counts.push(chip(`abgebrochen bei ${Math.max(job.item || 0, 1)} von ${job.items}`, ''));

      const msg = job.error ? h('div', { class: 'dl-msg ' + (job.status === 'failed' ? 'bad' : 'hint'), role: job.status === 'failed' ? 'alert' : null },
        icon('alert'), h('span', { text: job.error })) : null;

      const actions = [];
      if (active) {
        const stop = button(job.status === 'queued' ? 'Entfernen' : 'Abbrechen', null, { small: true, danger: true });
        stop.addEventListener('click', busy(stop, () => drop(job)));
        stop.disabled = job.status === 'canceling';
        actions.push(stop);
      } else {
        if (job.status === 'done' && hasFiles) actions.push(h('a', { class: 'button small', href: folderHref(jobFolder(job)) }, icon('folder'), 'Öffnen'));
        const remove = h('button', { class: 'button small icon-only', type: 'button', 'aria-label': 'Auftrag aus der Liste entfernen', title: 'Aus der Liste entfernen' }, icon('remove'));
        remove.addEventListener('click', busy(remove, () => drop(job)));
        actions.push(remove);
      }

      return h('li', { class: 'dl-job is-' + job.status },
        h('span', { class: 'dl-icon', title: label }, icon(DL_ICON[job.status] || 'note')),
        h('div', { class: 'dl-main' }, what, link, meta, progress,
          counts.length ? h('div', { class: 'dl-counts' }, counts) : null, msg),
        h('div', { class: 'actions' }, actions));
    }

    function jobGroups() {
      const order = { running: 0, canceling: 0, queued: 1 };
      const live = data.jobs.filter(dlActive).sort((a, b) => order[a.status] - order[b.status] || String(a.created_at).localeCompare(String(b.created_at)));
      const past = data.jobs.filter((j) => !dlActive(j));
      const n = (st) => data.jobs.filter((j) => st.includes(j.status)).length;
      const sum = [[n(['running', 'canceling']), 'lädt', 'run'], [n(['queued']), 'wartet', ''], [n(['done']), 'fertig', 'ok'],
        [n(['failed']), 'fehlgeschlagen', 'bad'], [n(['canceled']), 'abgebrochen', '']].filter(([c]) => c);
      let place = 0;
      const out = [];
      if (live.length) out.push(h('h3', { class: 'dl-group', text: 'Läuft' }),
        h('ul', { class: 'dl-list' }, live.map((j) => jobLine(j, j.status === 'queued' ? ++place : 0))));
      if (past.length) out.push(h('h3', { class: 'dl-group', text: 'Verlauf' }), h('ul', { class: 'dl-list' }, past.map((j) => jobLine(j, 0))));
      return { out, sum };
    }

    function render() {
      submit.disabled = !data.available || !data.writable;
      fillFolders();
      updateForm();
      // replaceChildren() macht aus null den Text „null“ – deshalb leeren und über append() (filtert null) füllen.
      statusPanel.replaceChildren();
      append(statusPanel, [
        h('h2', { text: 'Downloader' }),
        h('dl', { class: 'readout' },
          h('dt', { text: 'yt-dlp' }),
          h('dd', null, h('span', { class: data.available ? 'lamp on' : 'lamp warn', text: data.available ? (data.version || 'bereit') : 'fehlt' })),
          h('dt', { text: 'Musikordner' }),
          h('dd', null, h('span', { class: data.writable ? 'lamp on' : 'lamp warn', text: data.writable ? 'beschreibbar' : 'nicht beschreibbar' })),
          h('dt', { text: 'Pfad' }), h('dd', { text: data.music_dir })),
        !data.available ? h('p', { class: 'form-error', text: 'yt-dlp fehlt im Container. Hol dir das aktuelle Image (docker compose pull) und starte neu.' }) : null,
        !data.writable ? h('p', { class: 'form-error', text: 'Der Server darf nicht in den Musikordner schreiben. Entferne „:ro“ beim /music-Volume und gib UID 1000 Schreibrechte (oder setze ORA_MUSIC_CHOWN: "true"), dann den Container neu starten.' }) : null,
        h('p', { class: 'note', text: 'ORA übernimmt Titel, Interpret, Playlist und Tracknummer und bettet das Vorschaubild ein, sofern es verfügbar ist. Vorhandene Dateien werden übersprungen – lade eine Playlist einfach erneut, um neue Titel nachzuholen.' })]);

      const clear = button('Erledigte entfernen', null, { small: true });
      clear.disabled = !data.jobs.some((j) => !dlActive(j));
      clear.addEventListener('click', busy(clear, async () => {
        await api('/api/downloads', { method: 'DELETE' });
        await refresh();
      }));
      const { out, sum } = jobGroups();
      jobsPanel.replaceChildren(
        h('div', { class: 'dl-jobs-head' },
          h('div', { class: 'dl-jobs-title' }, h('h2', { text: 'Aufträge' }),
            sum.length ? h('p', { class: 'dl-sum', 'aria-live': 'polite' }, sum.map(([c, t, cls]) => h('span', { class: cls, text: `${c} ${t}` }))) : null),
          clear),
        ...(out.length ? out : [h('p', { class: 'note', text: 'Noch keine Downloads. Füge oben einen Link ein.' })]));
    }

    let wasActive = data.jobs.some(dlActive);
    let idleTicks = 0;
    async function refresh() {
      try { data = await api('/api/downloads'); } catch (err) { fail(err); return; }
      const active = data.jobs.some(dlActive);
      if (wasActive && !active) toast('Downloads fertig – die Bibliothek ist aktualisiert.');
      wasActive = active;
      render();
    }

    render();
    updateForm();
    /* Während Downloads laufen alle 2 s, sonst alle 20 s nachsehen (z. B. Aufträge aus der App) */
    viewTimer = setInterval(() => {
      if (document.hidden) return;
      idleTicks = wasActive ? 0 : idleTicks + 1;
      if (wasActive || idleTicks % 10 === 0) refresh();
    }, 2000);

    return [
      head('Downloads', 'Videos und ganze Playlists von YouTube als Audio in deine Ordner laden.'),
      h('div', { class: 'panels' }, form, statusPanel),
      jobsPanel,
    ];
  }

  /* ---------- Router ---------- */

  const ROUTES = {
    start: viewStart, mixe: viewMixes, rueckblick: viewStats, pflege: viewCare,
    alben: viewAlbums, album: viewAlbum, interpreten: viewArtists, interpret: viewArtist, titel: viewTracks, ordner: viewFolders,
    suche: viewSearch, warteschlange: viewQueue, downloads: viewDownloads, verwaltung: viewAdmin,
    favoriten: viewFavorites, playlists: viewPlaylists, playlist: viewPlaylist,
  };
  const moreNav = $('#nav-more');
  moreNav.addEventListener('click', () => {
    const links = [...document.querySelectorAll('.nav .more-page:not([hidden]) a')].map((link) => {
      const item = h('a', { class: 'menu-item', href: link.hash, onclick: closeDialog,
        'aria-current': link.getAttribute('aria-current') }, $('svg', link).cloneNode(true), link.textContent);
      return h('li', null, item);
    });
    openDialog('Mehr', [h('ul', { class: 'menu' }, links)]);
  });
  let routeToken = 0;
  let currentRoute = '';

  function parseHash() {
    const raw = location.hash.replace(/^#\/?/, '');
    const [name, ...rest] = raw.split('/');
    let arg = rest.join('/');
    try { arg = decodeURIComponent(arg); } catch { /* ungültige Kodierung */ }
    if (!isAdmin && ['pflege', 'downloads'].includes(name)) return { name: 'verwaltung', arg: '' };
    return { name: Object.hasOwn(ROUTES, name) ? name : 'start', arg };
  }

  /* Bibliothek live nachladen, sobald der Server neue, geänderte oder gelöschte Musik erkannt hat */
  const LIBRARY_VIEWS = new Set(['start', 'ordner', 'alben', 'album', 'interpreten', 'interpret', 'titel', 'favoriten', 'playlists', 'playlist', 'warteschlange', 'suche']);
  let libraryChanged;
  async function watchLibrary() {
    if ($('#shell').hidden || document.hidden) return;
    let st;
    try { st = await api('/api/library/status'); } catch { return; }
    const changed = libraryChanged !== undefined && st.changed_at !== libraryChanged;
    libraryChanged = st.changed_at;
    if (!changed) return;
    for (const id of cache.keys()) stale.add(id);
    if (!LIBRARY_VIEWS.has(currentRoute)) return;
    /* Den Albumfilter übernimmt route auch während der Eingabe. */
    if (currentRoute !== 'alben' && [...view.querySelectorAll('input, select')].some(
      (el) => el === document.activeElement || (el.type !== 'checkbox' && el.value))) return;
    route({ quiet: true });
  }

  async function route({ focus = false, quiet = false } = {}) {
    if ($('#shell').hidden) return;
    clearInterval(viewTimer);
    viewTimer = null;
    const { name, arg } = parseHash();
    currentRoute = name;
    for (const link of document.querySelectorAll('[data-nav]')) {
      if (link.dataset.nav.split(' ').includes(name)) {
        link.setAttribute('aria-current', 'page');
        if (link.closest('.nav').scrollWidth > link.closest('.nav').clientWidth) link.scrollIntoView({ block: 'nearest', inline: 'nearest' });
      }
      else link.removeAttribute('aria-current');
    }
    moreNav.classList.toggle('active', Boolean($('.nav .more-page [aria-current="page"]')));
    if (!quiet && name !== 'suche') $('#search').value = '';
    const token = ++routeToken;
    const scroll = [window.scrollX, window.scrollY, view.scrollTop];
    if (!quiet) view.replaceChildren(h('p', { class: 'loading', text: 'Lade …' }));
    try {
      const content = await ROUTES[name](arg);
      if (token !== routeToken) return;
      // Erst nach der Anfrage auslesen, damit auch die letzte Eingabe erhalten bleibt.
      const oldFilter = quiet && name === 'alben' && $('.filter', view);
      const focused = oldFilter === document.activeElement;
      view.replaceChildren();
      append(view, [content]);
      const filter = oldFilter && $('.filter', view);
      if (filter) {
        filter.value = oldFilter.value;
        filter.dispatchEvent(new Event('input'));
        if (focused) {
          filter.focus({ preventScroll: true });
          filter.setSelectionRange(oldFilter.selectionStart, oldFilter.selectionEnd, oldFilter.selectionDirection);
        }
      }
      if (name === 'warteschlange') queueSignature = `${P.target}|${P.queue.join()}`;
      renderPlayer();
      markPlaying();
      if (quiet) {
        view.scrollTop = scroll[2];
        window.scrollTo(scroll[0], scroll[1]);
        return;
      }
    } catch (err) {
      if (token !== routeToken || err.status === 401 || quiet) return;
      view.replaceChildren(head(err.status === 404 ? 'Nicht gefunden' : 'Das hat nicht geklappt'),
        h('p', { class: 'form-error', text: err.message }),
        h('a', { class: 'button', href: '#/ordner', text: 'Zu den Ordnern' }));
    }
    view.scrollTop = 0;
    window.scrollTo(0, 0);
    if (focus) view.focus({ preventScroll: true });
  }

  /* Warteschlangen-Ansicht neu aufbauen, wenn sich Inhalt oder Ziel ändern; sonst nur Markierung setzen */
  let queueSignature = '';
  function queueChanged() {
    if (isPlaying() && !isServer()) prepareNext();
    const signature = `${P.target}|${P.queue.join()}`;
    const currentPage = $('[data-current-page]', view);
    if (currentPage) currentPage.hidden = playingPage() === queuePage;
    const follow = currentRoute === 'warteschlange' && !parseHash().arg && queuePage !== playingPage();
    if (signature !== queueSignature || follow) {
      queueSignature = signature;
      if (currentRoute === 'warteschlange' && !$('#shell').hidden) { route(); return; }
    }
    markPlaying();
  }

  /* ---------- Anmeldung ---------- */

  let currentUser = null;
  let started = false;

  function browserName() {
    const ua = navigator.userAgent;
    const browser = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /OPR\//.test(ua) ? 'Opera'
      : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : 'Browser';
    const os = /Android/.test(ua) ? 'Android' : /iPhone|iPad|iPod/.test(ua) ? 'iOS' : /Windows/.test(ua) ? 'Windows'
      : /Mac OS X/.test(ua) ? 'macOS' : /Linux/.test(ua) ? 'Linux' : '';
    return os ? `${browser} auf ${os}` : browser;
  }

  function revealPassword(visible) {
    $('#login-pass').type = visible ? 'text' : 'password';
    const control = $('#login-reveal');
    control.textContent = visible ? 'Verbergen' : 'Zeigen';
    control.setAttribute('aria-label', visible ? 'Passwort verbergen' : 'Passwort anzeigen');
  }
  $('#login-reveal').addEventListener('click', () => revealPassword($('#login-pass').type === 'password'));

  function showLogin() {
    ++sessionEpoch;
    currentUser = null;
    clearTimeout(volumeTimer);
    pendingShare = null;
    cancelTransition();
    sleep(0);
    clearInterval(pollTimer);
    clearInterval(viewTimer);
    pollTimer = viewTimer = null;
    clearTimeout(searchTimer);
    ++loadSeq;
    ++routeToken;
    closeDialog();
    $('#dialog-body').replaceChildren();
    $('#dialog-title').textContent = '';
    view.replaceChildren();
    $('#search').value = '';
    savePosition();
    $('#shell').hidden = true;
    if (!isServer()) P.position = browserPosition();
    P.pendingSeek = P.sourceTrack = P.server = null;
    audio.pause();
    audio.removeAttribute('src');
    audio.load();
    Object.assign(P, { target: 'browser', queue: [], index: -1, position: 0, order: null,
      shuffle: false, repeat: 'off', volume: 80, serverAvailable: false });
    document.documentElement.style.removeProperty('--album-tint');
    lastSaved = null;
    cache.clear();
    stale.clear();
    lastMetadata = undefined;
    $('#now-cover').replaceChildren();
    $('#now-title').textContent = $('#now-artist').textContent = $('#now-artist').title = '';
    updateMediaSession(null);
    if ('mediaSession' in navigator) navigator.mediaSession.playbackState = 'none';
    revealPassword(false);
    $('#login').hidden = false;
    $('#login-pass').value = '';
    document.title = 'Anmelden | ORA Music';
    ($('#login-user').value ? $('#login-pass') : $('#login-user')).focus();
  }

  async function startApp({ username, role }) {
    isAdmin = role !== 'listener';
    currentUser = username;
    STORE_KEY = isAdmin ? 'ora.player' : 'ora.player.' + username;
    $('[data-nav=downloads]').parentElement.hidden = !isAdmin;
    const link = $('[data-nav=verwaltung]');
    link.setAttribute('aria-label', isAdmin ? 'Verwaltung' : 'Mein Konto');
    $('span', link).textContent = isAdmin ? 'Verwaltung' : 'Mein Konto';
    $('span', link).dataset.short = isAdmin ? 'Admin' : 'Konto';
    targetSelect.hidden = !isAdmin;
    libraryChanged = undefined;
    $('#login').hidden = true;
    $('#shell').hidden = false;
    try {
      const info = await api('/api/info');
      P.serverAvailable = isAdmin && info.server_speaker.available;
      P.serverReason = info.server_speaker.reason;
    } catch { P.serverAvailable = false; }
    updateTargetOption();
    if ($('#shell').hidden) return;
    restore();
    if (P.target === 'server' && !P.serverAvailable) P.target = 'browser';
    if (isServer()) serverEntries = P.queue.map(() => ({}));
    targetSelect.value = P.target;
    applyVolume();
    if (P.target === 'browser' && P.queue.length) {
      try {
        await ensureTracks([P.queue[P.index]]);
      } catch { /* später erneut */ }
      applyVolume();
    }
    if (!started) {
      started = true;
      setupPlayer();
      window.addEventListener('hashchange', () => {
        clearTimeout(searchTimer);
        route({ focus: true });
      });
      $('.skip').addEventListener('click', (event) => {
        event.preventDefault();
        view.focus();
      });
      watchLibrary(); /* Ausgangsstand sofort merken, damit keine Änderung verloren geht */
      setInterval(watchLibrary, 3000);
    }
    schedulePoll();
    renderPlayer();
    await route();
  }

  const compactTarget = matchMedia('(max-width: 760px)');
  compactTarget.addEventListener('change', updateTargetOption);
  function updateTargetOption() {
    const option = targetSelect.querySelector('option[value=server]');
    option.disabled = !P.serverAvailable;
    targetSelect.querySelector('option[value=browser]').textContent = compactTarget.matches ? 'Browser' : 'Dieser Browser';
    const name = compactTarget.matches ? 'Server' : 'Server-Lautsprecher';
    option.textContent = P.serverAvailable ? name : name + ' (nicht verfügbar)';
    if (!P.serverAvailable && P.target === 'server') {
      P.target = 'browser';
      targetSelect.value = 'browser';
      schedulePoll();
    }
  }

  async function logoutSelf() {
    try { await api('/api/auth/logout', { method: 'POST' }); } catch (err) { if (err.status !== 401) { fail(err); return; } }
    showLogin();
    toast('Du bist abgemeldet.');
  }

  $('#login-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const error = $('#login-error');
    const username = $('#login-user').value.trim();
    const password = $('#login-pass').value;
    error.textContent = '';
    if (!username || !password) {
      error.textContent = 'Gib Benutzername und Passwort ein.';
      $(username ? '#login-pass' : '#login-user').focus();
      return;
    }
    revealPassword(false);
    const submit = $('#login-form button[type=submit]');
    submit.disabled = true;
    try {
      await api('/api/auth/session', { method: 'POST', body: { username, password, device_name: browserName() } });
      $('#login-pass').value = '';
      await startApp(await api('/api/auth/me'));
    } catch (err) {
      error.textContent = err.message;
      $('#login-pass').select();
    } finally { submit.disabled = false; }
  });

  /* Suche: Enter springt zur Suche, Tippen aktualisiert sie nach kurzer Pause */
  let searchTimer;
  $('#search-form').addEventListener('submit', (event) => {
    event.preventDefault();
    clearTimeout(searchTimer);
    const q = $('#search').value.trim();
    if (!q) return;
    const target = '#/suche/' + encodeURIComponent(q);
    if (location.hash === target) view.focus();
    else location.hash = target;
  });
  $('#search').addEventListener('input', () => {
    clearTimeout(searchTimer);
    const q = $('#search').value.trim();
    if (!q) {
      if (currentRoute === 'suche') {
        history.replaceState(null, '', '#/suche');
        route();
      }
      return;
    }
    searchTimer = setTimeout(() => {
      const target = '#/suche/' + encodeURIComponent(q);
      if (location.hash === target) return;
      // Tippen lässt den Fokus im Suchfeld. Enter wechselt bewusst zu den Ergebnissen.
      if (currentRoute === 'suche') history.replaceState(null, '', target);
      else history.pushState(null, '', target);
      route();
    }, q.length === 1 ? 600 : 350);
  });

  /* Start */
  api('/api/auth/me').then(startApp, (err) => {
    if (err.status !== 401) {
      showLogin();
      $('#login-error').textContent = err.message;
    }
  });
})();
