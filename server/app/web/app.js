'use strict';
/* ora-music Weboberfläche: Bibliothek, Web-Player, Server-Lautsprecher, Spotify und Verwaltung.
   Kein innerHTML mit Daten – alles wird über den DOM-Builder h() erzeugt. */
(() => {
  const $ = (sel, root = document) => root.querySelector(sel);
  const SVG = 'http://www.w3.org/2000/svg';
  const view = $('#view');
  const audio = $('#audio');
  const seek = $('#seek');
  const volume = $('#volume');
  const targetSelect = $('#target');
  const toggleBtn = $('#btn-toggle');
  const STORE_KEY = 'ora.player';

  /* ---------- Hilfen ---------- */

  class ApiError extends Error {
    constructor(detail, code, status) { super(detail); this.code = code; this.status = status; }
  }

  async function api(path, { method = 'GET', body } = {}) {
    const headers = { Accept: 'application/json' };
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
    if (res.status === 204) return null;
    let data = null;
    try { data = await res.json(); } catch { /* keine JSON-Antwort */ }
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

  function cover(url) {
    const blank = () => h('div', { class: 'cover-blank' }, icon('disc'));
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

  /* ---------- Titel-Zwischenspeicher ---------- */

  const cache = new Map();
  const remember = (list) => { for (const t of list || []) if (t && t.id) cache.set(t.id, t); return list; };

  async function ensureTracks(ids) {
    const missingIds = [...new Set(ids)].filter((id) => !cache.has(id));
    const gone = new Set();
    for (let i = 0; i < missingIds.length; i += 6) {
      await Promise.all(missingIds.slice(i, i + 6).map(async (id) => {
        try { remember([await api('/api/tracks/' + encodeURIComponent(id))]); } catch (err) {
          if (err.status === 404) gone.add(id); else throw err;
        }
      }));
    }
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
    mode: 'ora',      // 'ora' = eigene Bibliothek, 'spotify' = Spotify im Browser
  };

  function save() {
    try {
      localStorage.setItem(STORE_KEY, JSON.stringify({
        target: P.target, queue: P.queue, index: P.index, volume: P.volume,
        position: P.target === 'browser' ? Math.round(browserPosition()) : 0,
      }));
    } catch { /* privater Modus oder voll */ }
  }

  function restore() {
    try {
      const saved = JSON.parse(localStorage.getItem(STORE_KEY) || '{}');
      if (Array.isArray(saved.queue)) P.queue = saved.queue.filter((id) => typeof id === 'string');
      if (Number.isInteger(saved.index)) P.index = saved.index;
      if (Number.isFinite(saved.position)) P.position = saved.position;
      if (Number.isFinite(saved.volume)) P.volume = Math.min(100, Math.max(0, saved.volume));
      if (saved.target === 'server') P.target = 'server';
    } catch { /* ignorieren */ }
    if (P.index >= P.queue.length) P.index = P.queue.length - 1;
    if (P.queue.length && P.index < 0) P.index = 0;
  }

  const isServer = () => P.target === 'server';
  const hasSource = () => Boolean(audio.getAttribute('src'));
  const browserPosition = () => (hasSource() ? audio.currentTime * 1000 : P.position);

  function currentTrack() {
    if (isSpotify()) return spotifyTrack();
    if (isServer()) return P.server && P.server.track ? P.server.track : cache.get(P.queue[P.index]) || null;
    return cache.get(P.queue[P.index]) || null;
  }

  function isPlaying() {
    if (isSpotify()) return Boolean(SP.state && !SP.state.paused);
    if (isServer()) return Boolean(P.server && P.server.state === 'playing');
    return hasSource() && !audio.paused && !audio.ended;
  }

  function position() {
    if (isSpotify()) {
      if (!SP.state) return 0;
      let pos = SP.state.position || 0;
      if (!SP.state.paused) pos += Date.now() - SP.stateAt;
      return Math.min(pos, SP.state.duration || pos);
    }
    if (isServer()) {
      if (!P.server) return 0;
      let pos = P.server.position_ms || 0;
      if (P.server.state === 'playing') pos += Date.now() - P.serverAt;
      return Math.min(pos, P.server.duration_ms || pos);
    }
    return browserPosition();
  }

  function duration() {
    if (isSpotify()) return (SP.state && SP.state.duration) || 0;
    if (isServer()) return (P.server && P.server.duration_ms) || 0;
    if (hasSource() && Number.isFinite(audio.duration)) return audio.duration * 1000;
    const track = currentTrack();
    return track ? track.duration_ms || 0 : 0;
  }

  function setServer(state) {
    if (!state) return;
    P.server = state;
    P.serverAt = Date.now();
    if (isServer()) {
      const changed = state.queue.join() !== P.queue.join() || state.index !== P.index;
      P.queue = state.queue.slice();
      P.index = state.queue.length ? state.index : -1;
      if (state.track) remember([state.track]);
      if (changed) queueChanged();
    }
    renderPlayer();
  }

  /* ---------- Spotify im Browser (Web Playback SDK) ---------- */

  const SP = {
    status: null,     // letzte Antwort von /api/spotify/status
    player: null,
    deviceId: null,
    ready: false,
    state: null,      // letzter Zustand vom SDK
    stateAt: 0,
    error: null,      // Hinweis für die Oberfläche
    sdk: null,        // Promise, solange das Skript lädt
    activated: false,
  };
  const isSpotify = () => P.mode === 'spotify';
  const SPOTIFY_ERRORS = {
    initialization_error: 'Dieser Browser kann Spotify nicht abspielen (kein DRM/Widevine). Nimm Chrome, Edge oder Firefox am Computer.',
    authentication_error: 'Spotify hat die Anmeldung abgelehnt. Verbinde Spotify neu.',
    account_error: 'Für die Wiedergabe im Browser braucht dein Spotify-Konto Premium.',
    playback_error: 'Spotify konnte den Titel nicht abspielen.',
  };

  function spotifyChanged() {
    renderPlayer();
    document.dispatchEvent(new CustomEvent('ora:spotify'));
  }

  function loadSpotifySdk() {
    if (window.Spotify && window.Spotify.Player) return Promise.resolve();
    if (SP.sdk) return SP.sdk;
    SP.sdk = new Promise((resolve, reject) => {
      window.onSpotifyWebPlaybackSDKReady = () => resolve();
      const script = document.createElement('script');
      script.src = 'https://sdk.scdn.co/spotify-player.js';
      script.async = true;
      script.onerror = () => {
        SP.sdk = null;
        script.remove();
        reject(new Error('Der Spotify-Player konnte nicht geladen werden. Prüfe die Internetverbindung.'));
      };
      document.head.append(script);
    });
    return SP.sdk;
  }

  function spotifyTrack() {
    const t = SP.state && SP.state.track_window && SP.state.track_window.current_track;
    if (!t) return null;
    const images = (t.album && t.album.images) || [];
    const best = images.slice().sort((a, b) => (b.width || 0) - (a.width || 0))[0];
    return {
      id: t.uri,
      title: t.name,
      artist: (t.artists || []).map((a) => a.name).join(', '),
      album: t.album ? t.album.name : '',
      cover_url: best ? best.url : null,
      duration_ms: SP.state.duration || 0,
      spotify: true,
    };
  }

  async function spotifyInit() {
    if (SP.player) return;
    if (!window.isSecureContext) {
      SP.error = 'Spotify spielt im Browser nur über HTTPS oder auf localhost. Öffne ora-music über eine HTTPS-Adresse.';
      spotifyChanged();
      return;
    }
    try { await loadSpotifySdk(); } catch (err) { SP.error = err.message; spotifyChanged(); return; }
    if (SP.player) return;
    const player = new window.Spotify.Player({
      name: `ora-music (${browserName()})`,
      getOAuthToken: (cb) => {
        api('/api/spotify/token').then((d) => cb(d.access_token)).catch(() => {
          SP.error = 'Die Spotify-Anmeldung ist abgelaufen. Verbinde Spotify neu.';
          spotifyChanged();
        });
      },
      volume: P.volume / 100,
    });
    SP.player = player;
    player.addListener('ready', ({ device_id: id }) => {
      SP.deviceId = id;
      SP.ready = true;
      SP.error = null;
      spotifyChanged();
    });
    player.addListener('not_ready', () => { SP.ready = false; spotifyChanged(); });
    player.addListener('player_state_changed', (state) => {
      SP.state = state;
      SP.stateAt = Date.now();
      if (state && !state.paused && !isSpotify()) enterSpotify();
      if (!state && isSpotify()) P.mode = 'ora'; // Wiedergabe ist auf ein anderes Gerät gewechselt
      spotifyChanged();
    });
    for (const [name, text] of Object.entries(SPOTIFY_ERRORS)) {
      player.addListener(name, ({ message }) => {
        console.warn(`Spotify ${name}: ${message}`);
        if (name === 'playback_error') { toast(text, true); return; }
        SP.error = text;
        SP.ready = false;
        spotifyChanged();
      });
    }
    const ok = await player.connect();
    if (!ok && !SP.error) { SP.error = 'Der Spotify-Player im Browser konnte nicht starten.'; spotifyChanged(); }
  }

  function spotifyDisconnect() {
    if (SP.player) SP.player.disconnect();
    Object.assign(SP, { player: null, deviceId: null, ready: false, state: null, error: null, activated: false });
    if (isSpotify()) P.mode = 'ora';
  }

  // Browser erlauben Ton erst nach einer Nutzeraktion – das SDK muss sein Audio-Element darin freischalten.
  function spotifyActivate() {
    if (SP.activated || !SP.player || !SP.player.activateElement) return;
    SP.activated = true;
    SP.player.activateElement().catch(() => { SP.activated = false; });
  }

  function enterSpotify() {
    if (isSpotify()) return;
    P.mode = 'spotify';
    if (hasSource() && !audio.paused) { audio.pause(); save(); }
    if (isServer() && P.server && P.server.state === 'playing') {
      api('/api/player/pause', { method: 'POST' }).then(setServer).catch(() => {});
    }
  }

  function leaveSpotify() {
    if (!isSpotify()) return;
    P.mode = 'ora';
    if (SP.player && SP.state && !SP.state.paused) SP.player.pause();
  }

  async function spotifyPlay(body) {
    spotifyActivate();
    if (!SP.player) await spotifyInit();
    if (!SP.ready || !SP.deviceId) {
      toast(SP.error || 'Der Spotify-Player im Browser ist noch nicht bereit. Versuche es gleich noch einmal.', true);
      return;
    }
    enterSpotify();
    await api('/api/spotify/play', { method: 'POST', body: { device_id: SP.deviceId, ...body } });
    spotifyChanged();
  }

  async function spotifyHere(play = true) {
    spotifyActivate();
    if (!SP.ready || !SP.deviceId) { toast(SP.error || 'Der Spotify-Player im Browser ist noch nicht bereit.', true); return; }
    enterSpotify();
    await api('/api/spotify/transfer', { method: 'POST', body: { device_id: SP.deviceId, play } });
    spotifyChanged();
  }

  let loadSeq = 0;
  async function loadBrowser(index, startMs = 0, autoplay = true) {
    const id = P.queue[index];
    if (!id) return;
    leaveSpotify();
    const seq = ++loadSeq;
    const gone = await ensureTracks([id]);
    if (seq !== loadSeq) return; // inzwischen wurde ein anderer Titel gewählt
    if (gone.size) {
      toast('Dieser Titel ist nicht mehr in der Bibliothek.', true);
      P.queue.splice(index, 1);
      if (!P.queue.length) { stopBrowser(); return; }
      return loadBrowser(Math.min(index, P.queue.length - 1), 0, autoplay);
    }
    const track = cache.get(id);
    P.index = index;
    P.position = startMs;
    P.pendingSeek = startMs > 0 ? startMs : null;
    audio.src = track.stream_url;
    audio.volume = P.volume / 100;
    audio.load();
    renderPlayer();
    queueChanged();
    save();
    if (autoplay) {
      try { await audio.play(); } catch (err) {
        if (err && err.name !== 'AbortError') toast('Der Browser hat die Wiedergabe blockiert. Drücke auf Abspielen.', true);
      }
    }
  }

  function stopBrowser() {
    audio.pause();
    audio.removeAttribute('src');
    audio.load();
    P.position = 0;
    renderPlayer();
  }

  async function serverPlay(ids, index, startMs, keepPaused) {
    leaveSpotify();
    let state = await api('/api/player/play', { method: 'POST', body: { track_ids: ids, start_index: index, position_ms: Math.round(startMs) } });
    if (keepPaused) state = await api('/api/player/pause', { method: 'POST' });
    setServer(state);
  }

  async function playQueue(ids, start = 0, startMs = 0) {
    if (!ids.length) return;
    try {
      if (isServer()) {
        await serverPlay(ids, start, startMs, false);
      } else {
        P.queue = ids.slice();
        await loadBrowser(start, startMs, true);
      }
    } catch (err) { fail(err); }
  }

  /* Warteschlange ersetzen, ohne die laufende Wiedergabe zu unterbrechen (im Browser) bzw.
     mit kurzem Neuladen an derselben Stelle (Server-Lautsprecher hat keine Queue-Bearbeitung). */
  async function applyQueue(ids, index, { restart = false } = {}) {
    if (!ids.length) return clearQueue();
    if (isServer()) {
      const wasPlaying = isPlaying();
      await serverPlay(ids, index, restart ? 0 : position(), !wasPlaying);
      return;
    }
    const wasPlaying = isPlaying();
    P.queue = ids;
    if (restart) {
      if (hasSource()) await loadBrowser(index, 0, wasPlaying);
      else { P.index = index; P.position = 0; }
    } else {
      P.index = index;
    }
    save();
    renderPlayer();
    queueChanged();
  }

  async function enqueue(ids, next = false) {
    if (!ids.length) return;
    if (!P.queue.length || P.index < 0) {
      await playQueue(ids, 0);
      return;
    }
    const at = next ? P.index + 1 : P.queue.length;
    const queue = [...P.queue.slice(0, at), ...ids, ...P.queue.slice(at)];
    try {
      await applyQueue(queue, P.index);
      toast(next ? `${plural(ids.length, 'Titel', 'Titel')} als Nächstes eingereiht.` : `${plural(ids.length, 'Titel', 'Titel')} zur Warteschlange hinzugefügt.`);
    } catch (err) { fail(err); }
  }

  async function removeAt(i) {
    const queue = P.queue.slice();
    queue.splice(i, 1);
    let index = P.index;
    const current = i === P.index;
    if (i < P.index) index -= 1;
    if (index >= queue.length) index = queue.length - 1;
    try { await applyQueue(queue, Math.max(0, index), { restart: current }); } catch (err) { fail(err); }
  }

  async function playAt(i) {
    try {
      if (isServer()) await serverPlay(P.queue, i, 0, false);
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
      save();
      renderPlayer();
      queueChanged();
    } catch (err) { fail(err); }
  }

  async function toggle() {
    try {
      if (isSpotify()) { spotifyActivate(); await SP.player.togglePlay(); return; }
      if (isServer()) { setServer(await api('/api/player/toggle', { method: 'POST' })); return; }
      if (!P.queue.length) { toast('Wähle zuerst ein Album oder einen Titel.'); return; }
      if (!hasSource()) { await loadBrowser(Math.max(0, P.index), P.position, true); return; }
      if (audio.paused) { leaveSpotify(); await audio.play(); } else audio.pause();
    } catch (err) { fail(err); }
  }

  async function next() {
    try {
      if (isSpotify()) { await SP.player.nextTrack(); return; }
      if (isServer()) { setServer(await api('/api/player/next', { method: 'POST' })); return; }
      if (P.index < P.queue.length - 1) await loadBrowser(P.index + 1, 0, true);
    } catch (err) { fail(err); }
  }

  async function previous() {
    try {
      if (isSpotify()) { await SP.player.previousTrack(); return; }
      if (isServer()) { setServer(await api('/api/player/previous', { method: 'POST' })); return; }
      if (!P.queue.length) return;
      if (browserPosition() > 3000 || P.index <= 0) {
        if (hasSource()) audio.currentTime = 0; else P.position = 0;
        renderPlayer();
      } else {
        await loadBrowser(P.index - 1, 0, true);
      }
    } catch (err) { fail(err); }
  }

  async function seekTo(ms) {
    try {
      if (isSpotify()) {
        await SP.player.seek(Math.round(ms));
        if (SP.state) { SP.state.position = ms; SP.stateAt = Date.now(); }
        renderPlayer();
        return;
      }
      if (isServer()) { setServer(await api('/api/player/seek', { method: 'POST', body: { position_ms: Math.round(ms) } })); return; }
      if (hasSource()) audio.currentTime = ms / 1000; else P.position = ms;
      save();
      renderPlayer();
    } catch (err) { fail(err); }
  }

  let volumeTimer;
  function changeVolume(value) {
    if (isSpotify()) {
      P.volume = value;
      audio.volume = value / 100;
      SP.player.setVolume(value / 100);
      save();
      return;
    }
    if (isServer()) {
      clearTimeout(volumeTimer);
      volumeTimer = setTimeout(() => {
        api('/api/player/volume', { method: 'POST', body: { volume: value } }).then(setServer, fail);
      }, 150);
      return;
    }
    P.volume = value;
    audio.volume = value / 100;
    save();
  }

  async function switchTarget(target) {
    if (target === P.target) return;
    leaveSpotify();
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
        if (ids.length && index >= 0) {
          await serverPlay(ids, index, pos, !wasPlaying).catch((err) => {
            if (wasPlaying) audio.play().catch(() => {});
            throw err;
          });
        }
        P.target = 'server';
        stopBrowser();
        setServer(P.server && ids.length ? P.server : await api('/api/player'));
        toast('Wiedergabe läuft jetzt über den Server-Lautsprecher.');
      } else {
        const state = await api('/api/player');
        const playing = state.state === 'playing';
        if (state.state !== 'stopped') await api('/api/player/stop', { method: 'POST' });
        P.target = 'browser';
        P.queue = state.queue.slice();
        P.index = state.queue.length ? state.index : -1;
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
    try { setServer(await api('/api/player')); } catch { /* nächster Versuch */ } finally { polling = false; }
  }
  function schedulePoll() {
    clearInterval(pollTimer);
    pollTimer = null;
    if (isServer()) { poll(); pollTimer = setInterval(poll, 1000); }
  }

  /* ---------- Player-Leiste ---------- */

  let lastCoverUrl;
  let lastTrackId;
  let lastPlaying = null;
  function renderPlayer() {
    const track = currentTrack();
    const playing = isPlaying();
    if ((track && track.id) !== lastTrackId) {
      lastTrackId = track && track.id;
      $('#now-title').textContent = track ? track.title : 'Nichts in der Wiedergabe';
      $('#now-artist').textContent = track ? track.artist || track.album || '' : 'Wähle ein Album oder einen Titel';
      $('#now-artist').title = track && track.album ? `Album: ${track.album}` : '';
      document.body.classList.toggle('spotify-mode', isSpotify());
      const url = track ? track.cover_url : null;
      if (url !== lastCoverUrl || !$('#now-cover').firstChild) {
        lastCoverUrl = url;
        $('#now-cover').replaceChildren(cover(url));
      }
      document.title = track ? `${track.title} – ${track.artist} | ora-music` : 'ora-music';
      updateMediaSession(track);
      markPlaying();
    }
    if (playing !== lastPlaying) {
      lastPlaying = playing;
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
    }
    $('#time-dur').textContent = fmt(dur);
    setFill(seek);
    const vol = isServer() && !isSpotify() ? (P.server ? P.server.volume : 0) : P.volume;
    if (document.activeElement !== volume) volume.value = String(vol);
    setFill(volume);
    if (isSpotify()) {
      const dis = (SP.state && SP.state.disallows) || {};
      toggleBtn.disabled = !SP.state;
      $('#btn-prev').disabled = !SP.state || Boolean(dis.skipping_prev);
      $('#btn-next').disabled = !SP.state || Boolean(dis.skipping_next);
    } else {
      const empty = !P.queue.length;
      toggleBtn.disabled = empty && !track;
      $('#btn-prev').disabled = empty;
      $('#btn-next').disabled = empty || P.index >= P.queue.length - 1;
    }
    if ('mediaSession' in navigator) navigator.mediaSession.playbackState = track ? (playing ? 'playing' : 'paused') : 'none';
  }

  function markPlaying() {
    const id = currentTrack() ? currentTrack().id : null;
    for (const row of view.querySelectorAll('tr[data-id]')) {
      const isQueueRow = row.dataset.queue !== undefined;
      const on = isQueueRow ? !isSpotify() && Number(row.dataset.queue) === P.index : row.dataset.id === id;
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
      try { navigator.mediaSession.setActionHandler(action, handler); } catch { /* nicht unterstützt */ }
    }
  }

  function setupPlayer() {
    toggleBtn.addEventListener('click', toggle);
    $('#btn-next').addEventListener('click', next);
    $('#btn-prev').addEventListener('click', previous);
    seek.addEventListener('input', () => {
      P.dragging = true;
      $('#time-pos').textContent = fmt(Number(seek.value));
      setFill(seek);
    });
    seek.addEventListener('change', () => {
      P.dragging = false;
      seekTo(Number(seek.value));
    });
    volume.addEventListener('input', () => { setFill(volume); changeVolume(Number(volume.value)); });
    targetSelect.addEventListener('change', () => switchTarget(targetSelect.value));

    audio.addEventListener('loadedmetadata', () => {
      if (P.pendingSeek != null) {
        try { audio.currentTime = P.pendingSeek / 1000; } catch { /* nicht seekbar */ }
        P.pendingSeek = null;
      }
      renderPlayer();
    });
    let lastSave = 0;
    audio.addEventListener('timeupdate', () => {
      if (!P.dragging) renderPlayer();
      if (Date.now() - lastSave > 5000) { lastSave = Date.now(); save(); }
    });
    for (const type of ['play', 'pause', 'durationchange']) audio.addEventListener(type, renderPlayer);
    audio.addEventListener('play', leaveSpotify);
    audio.addEventListener('ended', () => {
      if (isServer()) return;
      if (P.index < P.queue.length - 1) loadBrowser(P.index + 1, 0, true);
      else { audio.currentTime = 0; audio.pause(); P.position = 0; save(); renderPlayer(); }
    });
    audio.addEventListener('error', () => {
      if (!hasSource() || isServer()) return;
      const code = audio.error ? audio.error.code : 0;
      toast(code === 4 ? 'Dieses Format kann der Browser nicht abspielen.' : 'Der Titel konnte nicht geladen werden.', true);
      renderPlayer();
    });

    document.addEventListener('keydown', (event) => {
      if (event.code !== 'Space' || event.repeat || event.ctrlKey || event.metaKey || event.altKey) return;
      if (event.target.closest('input, textarea, select, button, a, [contenteditable]')) return;
      if ($('#shell').hidden) return;
      event.preventDefault();
      toggle();
    });
    document.addEventListener('visibilitychange', () => { if (!document.hidden) poll(); });
    window.addEventListener('pagehide', save);
    setInterval(() => { if ((isSpotify() ? isPlaying() : isServer()) && !P.dragging) renderPlayer(); }, 500);
    document.addEventListener('pointerdown', spotifyActivate, { capture: true });
    setupMediaSession();
  }

  /* ---------- Bausteine ---------- */

  function record(album) {
    return h('a', { class: 'record', href: '#/album/' + encodeURIComponent(album.id), 'data-filter': fold(`${album.title} ${album.artist}`) },
      h('div', { class: 'sleeve' }, cover(album.cover_url)),
      h('div', { class: 'title', text: album.title }),
      h('div', { class: 'meta' }, h('span', { text: album.artist || '' }), album.year ? h('span', { class: 'year', text: album.year }) : null));
  }

  function shelf(albums) {
    return h('div', { class: 'shelf' }, albums.map(record));
  }

  function miniButton(name, label, onclick) {
    return h('button', { class: 'mini', type: 'button', 'aria-label': label, title: label,
      onclick: (event) => { event.stopPropagation(); onclick(); } }, icon(name));
  }

  /* list: Titel; options.play(i) startet die Wiedergabe ab i; options.queue = Ansicht der Warteschlange */
  function trackTable(list, { play, numbers = 'index', album = true, queue = false } = {}) {
    const multiDisc = new Set(list.map((t) => t.disc_no || 1)).size > 1;
    const number = (t, i) => {
      if (numbers !== 'track' || !t.track_no) return i + 1;
      return multiDisc ? `${t.disc_no || 1}.${String(t.track_no).padStart(2, '0')}` : t.track_no;
    };
    const rows = list.map((t, i) => {
      const ops = queue
        ? [miniButton('remove', 'Aus der Warteschlange entfernen', () => removeAt(i))]
        : [miniButton('next-up', 'Als Nächstes abspielen', () => enqueue([t.id], true)),
           miniButton('queue', 'Zur Warteschlange hinzufügen', () => enqueue([t.id]))];
      const row = h('tr', { class: 'row', 'data-id': t.id, onclick: () => play(i) },
        h('td', { class: 'num', text: number(t, i) }),
        h('td', null, h('div', { class: 'cell-track' },
          queue || album ? h('div', { class: 'thumb' }, cover(t.cover_url)) : null,
          h('div', null,
            h('button', { class: 'play-btn t-title', type: 'button', text: t.title,
              onclick: (event) => { event.stopPropagation(); play(i); } }),
            h('div', { class: 't-sub', text: t.artist })))),
        album ? h('td', { class: 'hide-s' }, h('a', { href: '#/album/' + encodeURIComponent(t.album_id), text: t.album,
          onclick: (event) => event.stopPropagation() })) : null,
        h('td', { class: 'dur', text: fmt(t.duration_ms) }),
        h('td', { class: 'ops' }, ops));
      if (queue) row.dataset.queue = String(i);
      return row;
    });
    return h('table', { class: 'tracks' },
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

  function libraryActions(ids) {
    return [
      button('Abspielen', () => playQueue(ids, 0), { primary: true, iconName: 'play' }),
      button('Zufällig', () => playQueue(shuffle(ids), 0), { iconName: 'shuffle' }),
      button('Anhängen', () => enqueue(ids), { iconName: 'queue' }),
    ];
  }

  const empty = (text) => h('p', { class: 'empty', text });

  /* ---------- Ansichten ---------- */

  async function viewAlbums() {
    const { items } = await api('/api/albums');
    if (!items.length) {
      return [head('Alben'), empty('Noch keine Musik gefunden. Lege Dateien in den Musikordner und starte unter „Verwaltung“ einen Scan.')];
    }
    const grid = shelf(items);
    const nothing = h('p', { class: 'empty', hidden: true, text: 'Kein Album passt zum Filter.' });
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
      } });
    return [head('Alben', plural(items.length, 'Album', 'Alben'), filter), grid, nothing];
  }

  async function viewAlbum(id) {
    const data = await api('/api/albums/' + encodeURIComponent(id));
    const { album, tracks } = data;
    remember(tracks);
    const ids = tracks.map((t) => t.id);
    const facts = [album.year, plural(tracks.length, 'Titel', 'Titel'), fmtLong(album.duration_ms)].filter(Boolean);
    return [
      h('div', { class: 'album-head' },
        h('div', { class: 'sleeve' }, cover(album.cover_url)),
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
    const { items } = await api('/api/tracks?limit=5000&artist=' + encodeURIComponent(name));
    remember(items);
    if (!items.length) return [head(name), empty('Von diesem Interpreten ist nichts in der Bibliothek.')];
    const albums = new Map();
    for (const t of items) {
      if (!albums.has(t.album_id)) {
        albums.set(t.album_id, { id: t.album_id, title: t.album, artist: t.album_artist || t.artist, year: t.year, cover_url: t.cover_url });
      }
    }
    const ids = items.map((t) => t.id);
    const sub = `${plural(albums.size, 'Album', 'Alben')}, ${plural(items.length, 'Titel', 'Titel')}`;
    return [
      head(name, sub, ...libraryActions(ids)),
      h('section', { class: 'section' }, h('h2', { text: 'Alben' }), shelf([...albums.values()])),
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
      parts.push(empty('Noch keine Musik gefunden. Lege Dateien in den Musikordner und starte unter „Verwaltung“ einen Scan.'));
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
  async function viewTracks(arg) {
    const page = Math.max(1, parseInt(arg, 10) || 1);
    const data = await api(`/api/tracks?limit=${PAGE}&offset=${(page - 1) * PAGE}`);
    remember(data.items);
    if (!data.total) return [head('Titel'), empty('Noch keine Titel in der Bibliothek.')];
    const pages = Math.max(1, Math.ceil(data.total / PAGE));
    const ids = data.items.map((t) => t.id);
    const pager = pages > 1 ? h('nav', { class: 'pager', 'aria-label': 'Seiten' },
      page > 1 ? h('a', { class: 'button small', href: `#/titel/${page - 1}`, text: 'Zurück' }) : null,
      h('span', { text: `Seite ${page} von ${pages}` }),
      page < pages ? h('a', { class: 'button small', href: `#/titel/${page + 1}`, text: 'Weiter' }) : null) : null;
    return [
      head('Titel', plural(data.total, 'Titel', 'Titel'),
        button('Seite abspielen', () => playQueue(ids, 0), { primary: true, iconName: 'play' }),
        button('Zufällig', () => playQueue(shuffle(ids), 0), { iconName: 'shuffle' })),
      trackTable(data.items, { play: (i) => playQueue(ids, i), numbers: 'index' }),
      pager,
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

  async function viewQueue() {
    const where = isServer() ? 'Server-Lautsprecher' : 'dieser Browser';
    if (!P.queue.length) return [head('Warteschlange', `Wiedergabe über ${where}`), empty('Die Warteschlange ist leer. Wähle ein Album oder einen Titel.')];
    const gone = await ensureTracks(P.queue);
    if (gone.size && !isServer()) {
      const current = P.queue[P.index];
      P.queue = P.queue.filter((id) => !gone.has(id));
      P.index = Math.max(0, P.queue.indexOf(current));
      save();
    }
    const list = P.queue.map((id) => cache.get(id)).filter(Boolean);
    const total = list.reduce((sum, t) => sum + (t.duration_ms || 0), 0);
    return [
      head('Warteschlange', `${plural(list.length, 'Titel', 'Titel')}, ${fmtLong(total)}. Wiedergabe über ${where}.`,
        button(isServer() ? 'Stoppen' : 'Leeren', clearQueue, { danger: true })),
      trackTable(list, { play: playAt, queue: true }),
    ];
  }

  let viewTimer = null;
  let spSearch = null;   // Brücke vom Suchfeld oben zur Spotify-Ansicht

  /* Spotify: Der Browser ist selbst das Spotify-Gerät (Web Playback SDK).
     Suche, Entdecken, Bibliothek und Detailseiten laufen über /api/spotify/*. */
  const spLink = (kind, id) => `#/sp-${kind}/${encodeURIComponent(id)}`;
  const spLast = { q: '', type: 'all', lib: 'playlists', range: 'short_term' };
  const SAVED = new Map();
  const uriKind = (uri) => String(uri || '').split(':')[1] || '';

  function artistLinks(item) {
    const refs = item.artist_refs && item.artist_refs.length ? item.artist_refs
      : (item.artists || []).map((name) => ({ id: null, name }));
    const out = [];
    refs.forEach((ref, i) => {
      if (i) out.push(', ');
      out.push(ref.id ? h('a', { href: spLink('artist', ref.id), text: ref.name, onclick: (event) => event.stopPropagation() }) : ref.name);
    });
    return out;
  }

  const SAVE_TEXT = {
    track: ['Zu deinen Lieblingssongs hinzugefügt.', 'Aus deinen Lieblingssongs entfernt.'],
    album: ['In deiner Bibliothek gespeichert.', 'Aus deiner Bibliothek entfernt.'],
    artist: ['Du folgst jetzt diesem Künstler.', 'Du folgst diesem Künstler nicht mehr.'],
    playlist: ['Playlist gespeichert.', 'Playlist aus deiner Bibliothek entfernt.'],
  };

  function heartButton(uri, { big = false } = {}) {
    const kind = uriKind(uri);
    const btn = big
      ? h('button', { class: 'button heart', type: 'button', 'data-heart': uri, 'data-big': '' },
        icon('heart'), h('span', { class: 'heart-text' }))
      : h('button', { class: 'mini heart', type: 'button', 'data-heart': uri,
        'aria-label': kind === 'track' ? 'Gefällt mir' : 'Speichern', title: kind === 'track' ? 'Gefällt mir' : 'Speichern' }, icon('heart'));
    btn.addEventListener('click', (event) => { event.stopPropagation(); });
    btn.addEventListener('click', busy(btn, () => toggleSaved(uri)));
    paintHeart(btn);
    return btn;
  }

  function paintHeart(btn) {
    const uri = btn.dataset.heart;
    const on = SAVED.get(uri) === true;
    btn.classList.toggle('on', on);
    btn.querySelector('svg').replaceWith(icon(on ? 'heart-fill' : 'heart'));
    if (btn.dataset.big !== undefined) {
      const artist = uriKind(uri) === 'artist';
      btn.querySelector('.heart-text').textContent = artist ? (on ? 'Folge ich' : 'Folgen') : (on ? 'Gespeichert' : 'Speichern');
    }
    btn.setAttribute('aria-pressed', on ? 'true' : 'false');
  }

  async function loadSaved(nodes) {
    const buttons = [nodes].flat(Infinity).filter(Boolean)
      .flatMap((node) => node.matches && node.matches('[data-heart]') ? [node] : [...(node.querySelectorAll ? node.querySelectorAll('[data-heart]') : [])]);
    const unknown = [...new Set(buttons.map((b) => b.dataset.heart).filter((uri) => !SAVED.has(uri)))];
    for (let i = 0; i < unknown.length; i += 40) {
      const batch = unknown.slice(i, i + 40);
      try {
        const data = await api('/api/spotify/library/contains?uris=' + batch.map(encodeURIComponent).join(','));
        for (const uri of batch) SAVED.set(uri, Boolean(data[uri]));
      } catch { return; }
    }
    buttons.forEach(paintHeart);
  }

  async function toggleSaved(uri) {
    const on = SAVED.get(uri) === true;
    await api('/api/spotify/library', { method: on ? 'DELETE' : 'PUT', body: { uris: [uri] } });
    SAVED.set(uri, !on);
    for (const btn of document.querySelectorAll('[data-heart]')) if (btn.dataset.heart === uri) paintHeart(btn);
    const text = SAVE_TEXT[uriKind(uri)];
    if (text) toast(text[on ? 1 : 0]);
  }

  async function spotifyQueue(uri) {
    await api('/api/spotify/queue', { method: 'POST', body: { uri, device_id: SP.deviceId || undefined } });
    toast('In die Spotify-Warteschlange gestellt.');
  }

  function spotifyCard(item, kind) {
    let sub;
    if (kind === 'album') sub = [(item.artists || []).join(', '), item.year].filter(Boolean).join(' · ');
    else if (kind === 'artist') sub = (item.genres || []).slice(0, 2).join(', ') || 'Künstler';
    else sub = [item.owner ? `von ${item.owner}` : null, item.total != null ? plural(item.total, 'Titel', 'Titel') : null].filter(Boolean).join(', ');
    const play = h('button', { class: 'sleeve-play', type: 'button', 'aria-label': `${item.name} abspielen`, title: 'Abspielen',
      onclick: (event) => { event.preventDefault(); event.stopPropagation(); spotifyPlay({ context_uri: item.uri }).catch(fail); } }, icon('play'));
    return h('div', { class: `sp-card${kind === 'artist' ? ' artist' : ''}` },
      h('a', { class: 'record', href: spLink(kind, item.id) },
        h('div', { class: 'sleeve' }, cover(item.image_url)),
        h('div', { class: 'title', text: item.name }),
        h('div', { class: 'meta' }, h('span', { text: sub }))),
      h('div', { class: 'sleeve-hit' }, play));
  }

  function windowPlay(items) {
    return (i) => {
      const start = Math.max(0, Math.min(i - 20, items.length - 100));
      return spotifyPlay({ uris: items.slice(start, start + 100).map((t) => t.uri), offset: i - start });
    };
  }

  function spotifyTracks(list, { play = null, album = true } = {}) {
    const items = [];
    const run = (i) => (play ? play(i, items) : windowPlay(items)(i)).catch(fail);
    const tbody = h('tbody');
    function row(t, i) {
      return h('tr', { class: 'row', 'data-id': t.uri, onclick: () => run(i) },
        h('td', { class: 'num', text: i + 1 }),
        h('td', null, h('div', { class: 'cell-track' },
          album ? h('div', { class: 'thumb' }, cover(t.image_url)) : null,
          h('div', null,
            h('button', { class: 'play-btn t-title', type: 'button', text: t.name,
              onclick: (event) => { event.stopPropagation(); run(i); } }),
            h('div', { class: 't-sub' }, t.explicit ? h('span', { class: 'explicit', title: 'Explizit', text: 'E' }) : null, artistLinks(t))))),
        album ? h('td', { class: 'hide-s t-sub' }, t.album_id ? h('a', { href: spLink('album', t.album_id), text: t.album || '', onclick: (event) => event.stopPropagation() }) : (t.album || '')) : null,
        h('td', { class: 'dur', text: fmt(t.duration_ms) }),
        h('td', { class: 'ops' }, heartButton(t.uri), miniButton('queue', `${t.name} in die Warteschlange`, () => spotifyQueue(t.uri).catch(fail))));
    }
    function addTracks(more) {
      const rows = more.map((t) => { items.push(t); return row(t, items.length - 1); });
      tbody.append(...rows);
      loadSaved(rows);
      markPlaying();
    }
    const table = h('table', { class: 'tracks' },
      h('thead', null, h('tr', null,
        h('th', { class: 'num' }, h('span', { class: 'sr', text: 'Nummer' }), '#'),
        h('th', { text: 'Titel' }),
        album ? h('th', { class: 'hide-s', text: 'Album' }) : null,
        h('th', { class: 'dur', text: 'Dauer' }),
        h('th', { class: 'ops' }, h('span', { class: 'sr', text: 'Aktionen' })))),
      tbody);
    list.forEach((t) => { items.push(t); tbody.append(row(t, items.length - 1)); });
    table.addTracks = addTracks;
    table.items = items;
    return table;
  }

  /* "Mehr laden": load(cursor) liefert { items, next } */
  function moreButton(next, load, add) {
    if (next == null) return null;
    let cursor = next;
    const wrap = h('div', { class: 'more' });
    const btn = button('Mehr laden', null, { small: true });
    btn.addEventListener('click', busy(btn, async () => {
      const { items, next: after } = await load(cursor);
      add(items);
      cursor = after;
      if (cursor == null || !items.length) wrap.remove();
    }));
    wrap.append(btn);
    return wrap;
  }

  function spList(kind, items, opts = {}) {
    return kind === 'track' ? spotifyTracks(items, opts) : h('div', { class: 'shelf' }, items.map((item) => spotifyCard(item, kind)));
  }
  function spAdd(kind, node, items) {
    if (kind === 'track') node.addTracks(items);
    else { const cards = items.map((item) => spotifyCard(item, kind)); node.append(...cards); loadSaved(cards); }
  }
  function pagedList(kind, first, next, load, opts) {
    const list = spList(kind, first, opts);
    return [list, moreButton(next, load, (items) => spAdd(kind, list, items))];
  }

  function sectionError(err) {
    if (/^SPOTIFY_(RECONNECT_REQUIRED|NOT_CONNECTED)$/.test(err.code)) {
      return h('div', { class: 'sp-error' }, h('p', { class: 'form-error', text: err.message }), spotifyConnectButton('Neu verbinden'));
    }
    return h('p', { class: 'form-error', text: err.message });
  }

  function spSection(title, load, { actions = null } = {}) {
    const body = h('div');
    const section = h('section', { class: 'section' },
      h('div', { class: 'section-head' }, h('h2', { text: title }), actions), body);
    let seq = 0;
    section.reload = async (fn = load) => {
      const mine = ++seq;
      body.replaceChildren(h('p', { class: 'loading', text: 'Lade …' }));
      try {
        const content = await fn();
        if (mine !== seq) return;
        body.replaceChildren();
        append(body, [content]);
        markPlaying();
        loadSaved(body);
      } catch (err) {
        if (mine !== seq || err.status === 401) return;
        body.replaceChildren(sectionError(err));
      }
    };
    section.reload();
    return section;
  }

  function chips(label, options, current, onpick) {
    const group = h('div', { class: 'chips', role: 'group', 'aria-label': label });
    const buttons = options.map(([value, text]) => h('button', { class: 'chip', type: 'button', 'data-value': value,
      'aria-pressed': value === current ? 'true' : 'false', text, onclick: () => group.pick(value) }));
    group.pick = (value) => {
      for (const b of buttons) b.setAttribute('aria-pressed', b.dataset.value === value ? 'true' : 'false');
      onpick(value);
    };
    group.append(...buttons);
    return group;
  }

  function spotifyConnectButton(label) {
    const connect = button(label, null, { primary: true, iconName: 'spotify' });
    connect.addEventListener('click', busy(connect, async () => {
      spotifyDisconnect();
      const { authorize_url: url } = await api('/api/spotify/login', { method: 'POST' });
      window.location.assign(url);
    }));
    return connect;
  }

  const SP_TABS = [['', 'Entdecken'], ['bibliothek', 'Bibliothek'], ['geraete', 'Geräte & Konto']];
  const SEARCH_TYPES = [['all', 'Alle'], ['track', 'Titel'], ['artist', 'Künstler'], ['album', 'Alben'], ['playlist', 'Playlists']];
  const SEARCH_KEYS = { track: 'tracks', artist: 'artists', album: 'albums', playlist: 'playlists' };
  const SEARCH_TITLES = { track: 'Titel', artist: 'Künstler', album: 'Alben', playlist: 'Playlists' };

  async function viewSpotify(arg) {
    const status = await api('/api/spotify/status');
    SP.status = status;
    SAVED.clear();
    const intro = 'Spotify läuft direkt hier im Browser: suchen, Neues entdecken, deine Bibliothek – ohne Spotify-App.';

    if (!status.configured || !status.connected || status.needs_reconnect) {
      const title = !status.configured ? 'Spotify ist noch nicht eingerichtet'
        : status.needs_reconnect ? 'Spotify einmal neu verbinden' : 'Spotify verbinden';
      const panel = h('section', { class: 'sp-setup' },
        h('h2', { text: title }),
        h('p', { text: status.next_step || 'Melde dich einmal bei Spotify an. Danach spielt dieser Browser deine Musik ab.' }),
        status.configured ? h('div', { class: 'actions' }, spotifyConnectButton(status.needs_reconnect ? 'Neu verbinden' : 'Mit Spotify verbinden')) : null,
        status.redirect_uri ? h('p', { class: 'note' }, 'Redirect-URI im Spotify-Dashboard: ', h('code', { text: status.redirect_uri })) : null,
        h('p', { class: 'note', text: 'Voraussetzungen: Spotify Premium und ein Browser am Computer (Chrome, Edge oder Firefox). Die Seite muss über HTTPS oder localhost geöffnet sein.' }));
      return [head('Spotify', intro), panel];
    }

    if (!SP.player && !SP.error) spotifyInit();
    const tab = SP_TABS.some(([key]) => key === arg) ? arg : '';
    if (tab) { spLast.q = ''; $('#search').value = ''; }   // Bibliothek/Geräte direkt aufgerufen: keine alte Suche zeigen

    /* Dieser Browser */
    const here = h('section', { class: 'sp-here', 'aria-live': 'polite' });
    function renderHere() {
      const track = isSpotify() ? spotifyTrack() : null;
      let lamp; let text;
      if (SP.error) { lamp = 'warn'; text = SP.error; }
      else if (!SP.ready) { lamp = ''; text = 'Der Spotify-Player startet …'; }
      else if (track) { lamp = 'on'; text = `Spielt hier: ${track.title}, ${track.artist}`; }
      else { lamp = 'on'; text = 'Bereit. Suche etwas oder wähle unten Musik aus.'; }
      const take = button('Wiedergabe hierher holen', null, { small: true, iconName: 'volume' });
      take.disabled = !SP.ready;
      take.addEventListener('click', busy(take, async () => { await spotifyHere(true); toast('Spotify spielt jetzt in diesem Browser.'); }));
      here.replaceChildren(
        h('div', { class: 'sp-here-text' },
          h('span', { class: `lamp ${lamp}`.trim(), 'aria-hidden': 'true' }),
          h('div', null, h('p', { class: 'sp-here-name', text: `ora-music (${browserName()})` }), h('p', { class: 'muted', text }))),
        SP.error && /neu/.test(SP.error) ? spotifyConnectButton('Neu verbinden') : take);
    }

    const content = h('div', { class: 'sp-content' });
    const tabs = h('nav', { class: 'sp-tabs', 'aria-label': 'Spotify-Bereiche' }, SP_TABS.map(([key, text]) => h('a', {
      href: key ? `#/spotify/${key}` : '#/spotify', text, 'aria-current': key === tab ? 'page' : null,
      onclick: (event) => {
        spLast.q = '';
        $('#search').value = '';
        if (key === tab) { event.preventDefault(); route(); }
      },
    })));

    /* Suche */
    const input = $('#search');   // im Spotify-Bereich sucht das Suchfeld oben bei Spotify
    let searchSeq = 0;
    let lastSig = null;
    let typeChips = null;

    function searchView(q) {
      const results = h('div', { class: 'sp-results', 'aria-live': 'polite' });
      typeChips = chips('Ergebnisse filtern', SEARCH_TYPES, spLast.type, (type) => { spLast.type = type; lastSig = null; runSearch(); });
      content.replaceChildren(typeChips, results);
      return results;
    }

    async function runSearch() {
      const q = input.value.trim();
      spLast.q = q;
      const sig = `${q}|${spLast.type}`;
      if (sig === lastSig) return;
      lastSig = sig;
      const seq = ++searchSeq;
      if (q.length < 2) { typeChips = null; showTab(); return; }
      const results = content.querySelector('.sp-results') || searchView(q);
      results.replaceChildren(h('p', { class: 'loading', text: 'Suche …' }));
      const type = spLast.type;
      const url = (t, offset = 0) => `/api/spotify/search?q=${encodeURIComponent(q)}&type=${t}&offset=${offset}`;
      try {
        const data = await api(url(type));
        if (seq !== searchSeq) return;
        const blocks = [];
        if (type === 'all') {
          for (const kind of ['track', 'artist', 'album', 'playlist']) {
            const items = data[SEARCH_KEYS[kind]];
            if (!items.length) continue;
            const all = button('Alle zeigen', () => typeChips.pick(kind), { small: true });
            blocks.push(h('section', { class: 'section' },
              h('div', { class: 'section-head' }, h('h2', { text: SEARCH_TITLES[kind] }), all),
              spList(kind, kind === 'track' ? items.slice(0, 5) : items)));
          }
        } else {
          const key = SEARCH_KEYS[type];
          const items = data[key];
          if (items.length) {
            blocks.push(h('section', { class: 'section' }, h('h2', { text: SEARCH_TITLES[type] }),
              pagedList(type, items, data.next_offset[key], async (offset) => {
                const more = await api(url(type, offset));
                return { items: more[key], next: more.next_offset[key] };
              })));
          }
        }
        results.replaceChildren(...(blocks.length ? blocks : [empty(`Nichts gefunden für „${q}“.`)]));
        markPlaying();
        loadSaved(results);
      } catch (err) {
        if (seq !== searchSeq || err.status === 401) return;
        results.replaceChildren(sectionError(err));
      }
    }
    let typing;
    spSearch = {
      alive: () => content.isConnected,
      later: () => { clearTimeout(typing); typing = setTimeout(runSearch, 350); },
      now: () => { clearTimeout(typing); lastSig = null; runSearch(); },
    };

    /* Entdecken */
    function discover() {
      const fresh = spSection('Neuerscheinungen', async () => {
        const data = await api('/api/spotify/new');
        if (!data.items.length) return empty('Gerade keine Neuerscheinungen gefunden.');
        return pagedList('album', data.items, data.next_offset, async (offset) => {
          const more = await api('/api/spotify/new?offset=' + offset);
          return { items: more.items, next: more.next_offset };
        });
      });
      const recent = spSection('Zuletzt gehört', async () => {
        const { items } = await api('/api/spotify/recent');
        if (!items.length) return empty('Noch nichts gehört. Sobald du etwas abspielst, taucht es hier auf.');
        const table = spotifyTracks(items.slice(0, 10));
        return [table, moreButton(items.length > 10 ? 10 : null, async (from) => ({ items: items.slice(from), next: null }), (more) => table.addTracks(more))];
      });
      const loadTop = (type) => async () => {
        const { items } = await api(`/api/spotify/top?type=${type}&range=${spLast.range}`);
        if (!items.length) return empty('Spotify kennt für diesen Zeitraum noch keine Favoriten.');
        return type === 'tracks' ? spotifyTracks(items) : spList('artist', items);
      };
      const ranges = chips('Zeitraum', [['short_term', '4 Wochen'], ['medium_term', '6 Monate'], ['long_term', '1 Jahr']], spLast.range,
        (range) => { spLast.range = range; topTracks.reload(); topArtists.reload(); });
      const topTracks = spSection('Deine Top-Titel', loadTop('tracks'), { actions: ranges });
      const topArtists = spSection('Deine Top-Künstler', loadTop('artists'));
      return [fresh, recent, topTracks, topArtists];
    }

    /* Bibliothek */
    function library() {
      const LIBS = [['playlists', 'Playlists'], ['tracks', 'Lieblingssongs'], ['albums', 'Alben'], ['artists', 'Künstler']];
      if (!LIBS.some(([key]) => key === spLast.lib)) spLast.lib = 'playlists';
      const loaders = {
        playlists: async () => {
          const data = await api('/api/spotify/playlists');
          if (!data.items.length) return empty('Du hast noch keine Playlists.');
          return pagedList('playlist', data.items, data.next_offset, async (offset) => {
            const more = await api('/api/spotify/playlists?offset=' + offset);
            return { items: more.items, next: more.next_offset };
          });
        },
        tracks: async () => {
          const data = await api('/api/spotify/library/tracks');
          if (!data.items.length) return empty('Noch keine Lieblingssongs. Tippe bei einem Titel auf das Herz.');
          const [table, more] = pagedList('track', data.items, data.next_offset, async (offset) => {
            const page = await api('/api/spotify/library/tracks?offset=' + offset);
            return { items: page.items, next: page.next_offset };
          });
          const all = button('Alle abspielen', () => windowPlay(table.items)(0).catch(fail), { primary: true, iconName: 'play', small: true });
          return [h('div', { class: 'lib-bar' }, h('p', { class: 'muted', text: plural(data.total, 'Lieblingssong', 'Lieblingssongs') }), all), table, more];
        },
        albums: async () => {
          const data = await api('/api/spotify/library/albums');
          if (!data.items.length) return empty('Noch keine gespeicherten Alben.');
          return pagedList('album', data.items, data.next_offset, async (offset) => {
            const more = await api('/api/spotify/library/albums?offset=' + offset);
            return { items: more.items, next: more.next_offset };
          });
        },
        artists: async () => {
          const data = await api('/api/spotify/library/artists');
          if (!data.items.length) return empty('Du folgst noch keinen Künstlern.');
          return pagedList('artist', data.items, data.next_after, async (after) => {
            const more = await api('/api/spotify/library/artists?after=' + encodeURIComponent(after));
            return { items: more.items, next: more.next_after };
          });
        },
      };
      const title = () => LIBS.find(([key]) => key === spLast.lib)[1];
      const section = spSection(title(), loaders[spLast.lib]);
      const picker = chips('Bibliothek', LIBS, spLast.lib, (lib) => {
        spLast.lib = lib;
        section.querySelector('h2').textContent = title();
        section.reload(loaders[lib]);
      });
      return [picker, section];
    }

    /* Geräte & Konto */
    function devicesAndAccount() {
      const devices = h('section', { class: 'section' }, h('h2', { text: 'Andere Geräte' }), h('p', { class: 'loading', text: 'Lade …' }));
      async function refreshDevices() {
        try {
          const { items } = await api('/api/spotify/devices');
          const others = items.filter((d) => d.id !== SP.deviceId);
          devices.replaceChildren(h('h2', { text: 'Andere Geräte' }),
            others.length ? h('ul', { class: 'devices' }, others.map((d) => {
              const move = button(d.is_active ? 'Spielt dort' : 'Dorthin wechseln', null, { small: true });
              move.disabled = Boolean(d.is_active || d.is_restricted || !d.id);
              move.addEventListener('click', busy(move, async () => {
                leaveSpotify();
                await api('/api/spotify/transfer', { method: 'POST', body: { device_id: d.id, play: true } });
                toast(`Spotify spielt jetzt auf „${d.name}“.`);
                setTimeout(refreshDevices, 800);
              }));
              const info = [d.type, d.volume_percent != null ? `Lautstärke ${d.volume_percent} %` : null, d.is_restricted ? 'nicht steuerbar' : null].filter(Boolean).join(', ');
              return h('li', null, h('div', null, h('div', { class: 'what', text: d.name }), h('div', { class: 'when', text: info })), move);
            })) : h('p', { class: 'muted', text: 'Keine weiteren Geräte. Du brauchst auch keine: Dieser Browser ist selbst ein Spotify-Gerät.' }));
        } catch (err) {
          if (err.status !== 401) devices.replaceChildren(h('h2', { text: 'Andere Geräte' }), sectionError(err));
        }
      }
      refreshDevices();
      viewTimer = setInterval(() => { if (!document.hidden && devices.isConnected) refreshDevices(); }, 15000);

      const account = status.account || {};
      const disconnect = button('Verbindung trennen', null, { danger: true, small: true });
      disconnect.addEventListener('click', busy(disconnect, async () => {
        await api('/api/spotify/logout', { method: 'POST' });
        spotifyDisconnect();
        SP.status = null;
        renderPlayer();
        toast('Spotify ist getrennt.');
        route();
      }));
      const accountBox = h('section', { class: 'section sp-account' }, h('h2', { text: 'Konto' }),
        h('p', null, 'Angemeldet als ', h('strong', { text: account.display_name || account.id || 'Spotify-Nutzer' }), '.'),
        disconnect);
      return [devices, accountBox];
    }

    function showTab() {
      content.replaceChildren();
      append(content, [tab === 'bibliothek' ? library() : tab === 'geraete' ? devicesAndAccount() : discover()]);
    }

    renderHere();
    const onChange = () => {
      if (!here.isConnected) { document.removeEventListener('ora:spotify', onChange); return; }
      renderHere();
      markPlaying();
    };
    document.addEventListener('ora:spotify', onChange);

    if (spLast.q.length >= 2) runSearch(); else showTab();
    return [head('Spotify', intro), here, tabs, content];
  }

  /* Spotify-Detailseiten */
  function spView(fn) {
    return async (id) => {
      if (!id) { location.hash = '#/spotify'; return []; }
      SAVED.clear();
      try {
        const out = await fn(id);
        if (!SP.player && !SP.error) spotifyInit();
        return out;
      } catch (err) {
        if (err.status === 409 && /^SPOTIFY_/.test(err.code)) return [head('Spotify'), sectionError(err)];
        throw err;
      }
    };
  }

  function spHead({ item, kind, kicker, round = false, by = null, facts = [], playBody }) {
    const play = button('Abspielen', null, { primary: true, iconName: 'play' });
    play.addEventListener('click', busy(play, () => spotifyPlay(playBody)));
    return h('div', { class: `album-head${round ? ' sp-artist-head' : ''}` },
      h('div', { class: 'sleeve' }, cover(item.image_url)),
      h('div', null,
        h('p', { class: 'kicker' }, icon('spotify'), kicker),
        h('h1', { text: item.name }),
        by ? h('p', { class: 'by' }, by) : null,
        facts.length ? h('ul', { class: 'facts' }, facts.filter(Boolean).map((f) => h('li', { text: f }))) : null,
        h('div', { class: 'actions' }, play, heartButton(item.uri, { big: true }))));
  }

  const ALBUM_TYPES = { album: 'Album', single: 'Single', compilation: 'Compilation' };

  async function viewSpAlbum(id) {
    const a = await api('/api/spotify/album/' + encodeURIComponent(id));
    const total = a.tracks.reduce((sum, t) => sum + (t.duration_ms || 0), 0);
    const out = [
      spHead({ item: a, kind: 'album', kicker: `Spotify · ${ALBUM_TYPES[a.album_type] || 'Album'}`, by: artistLinks(a),
        facts: [a.year, plural(a.total || a.tracks.length, 'Titel', 'Titel'), total ? fmtLong(total) : null], playBody: { context_uri: a.uri } }),
      a.tracks.length ? spotifyTracks(a.tracks, { album: false, play: (i, items) => spotifyPlay({ context_uri: a.uri, offset_uri: items[i].uri }) }) : empty('Dieses Album hat keine abspielbaren Titel.'),
    ];
    loadSaved(out);
    return out;
  }

  async function viewSpArtist(id) {
    const a = await api('/api/spotify/artist/' + encodeURIComponent(id));
    const out = [
      spHead({ item: a, kind: 'artist', kicker: 'Spotify · Künstler', round: true,
        facts: [(a.genres || []).slice(0, 3).join(', ') || null], playBody: { context_uri: a.uri } }),
      a.tracks.length ? h('section', { class: 'section' }, h('h2', { text: 'Beliebte Titel' }), spotifyTracks(a.tracks)) : null,
      h('section', { class: 'section' }, h('h2', { text: 'Alben und Singles' }),
        a.albums.length ? pagedList('album', a.albums, a.albums_next_offset, async (offset) => {
          const more = await api(`/api/spotify/artist/${encodeURIComponent(id)}/albums?offset=${offset}`);
          return { items: more.items, next: more.next_offset };
        }) : empty('Keine Alben gefunden.')),
    ];
    loadSaved(out);
    return out;
  }

  async function viewSpPlaylist(id) {
    const p = await api('/api/spotify/playlist/' + encodeURIComponent(id));
    const description = p.description ? new DOMParser().parseFromString(p.description, 'text/html').body.textContent.trim() : '';
    let body;
    if (!p.readable || !p.tracks) {
      body = h('p', { class: 'note', text: 'Spotify zeigt die Titel fremder Playlists in diesem Modus nicht an. Mit „Abspielen“ läuft sie trotzdem komplett.' });
    } else if (!p.tracks.length) {
      body = empty('Diese Playlist ist leer.');
    } else {
      body = pagedList('track', p.tracks, p.next_offset, async (offset) => {
        const more = await api(`/api/spotify/playlist/${encodeURIComponent(id)}/items?offset=${offset}`);
        return { items: more.items, next: more.next_offset };
      }, { play: (i, items) => spotifyPlay({ context_uri: p.uri, offset_uri: items[i].uri }) });
    }
    const out = [
      spHead({ item: p, kind: 'playlist', kicker: 'Spotify · Playlist',
        facts: [p.owner ? `von ${p.owner}` : null, p.total != null ? plural(p.total, 'Titel', 'Titel') : null], playBody: { context_uri: p.uri } }),
      description ? h('p', { class: 'sp-desc', text: description }) : null,
      body,
    ];
    loadSaved(out);
    return out;
  }

  const SCAN_STEPS = [[0, 'Aus'], [60, 'jede Minute'], [120, 'alle 2 Minuten'], [300, 'alle 5 Minuten'], [900, 'alle 15 Minuten'], [3600, 'jede Stunde']];

  async function viewAdmin() {
    const [info, library, settings, sessions, spotify] = await Promise.all([
      api('/api/info'), api('/api/library/status'), api('/api/settings'), api('/api/auth/sessions'),
      api('/api/spotify/status').catch((err) => ({ error: err.message })),
    ]);
    P.serverAvailable = info.server_speaker.available;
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
          h('dt', { text: 'Letzter Scan' }), h('dd', { text: fmtDate(st.last_scan_at) })),
        h('label', { for: 'scan-interval', text: 'Automatisch scannen' }), interval,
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

    /* Spotify */
    let spotifyState = 'nicht eingerichtet';
    let spotifyLamp = 'lamp';
    if (spotify.error) { spotifyState = 'Fehler'; spotifyLamp = 'lamp warn'; } else if (spotify.connected) { spotifyState = 'verbunden'; spotifyLamp = 'lamp on'; } else if (spotify.configured) spotifyState = 'nicht verbunden';
    const spotifyPanel = h('div', { class: 'panel' },
      h('h2', { text: 'Spotify' }),
      h('dl', { class: 'readout' },
        h('dt', { text: 'Status' }), h('dd', null, h('span', { class: spotifyLamp, text: spotifyState })),
        spotify.account ? [h('dt', { text: 'Konto' }), h('dd', { text: spotify.account.display_name || '–' })] : null,
        spotify.redirect_uri ? [h('dt', { text: 'Redirect-URI' }), h('dd', null, h('code', { text: spotify.redirect_uri }))] : null),
      spotify.error || spotify.next_step ? h('p', { class: 'note', text: spotify.error || spotify.next_step }) : null,
      h('a', { class: 'button', href: '#/spotify', text: 'Spotify öffnen' }));

    /* Server */
    const serverPanel = h('div', { class: 'panel' },
      h('h2', { text: 'Server' }),
      h('dl', { class: 'readout' },
        h('dt', { text: 'Programm' }), h('dd', { text: info.name }),
        h('dt', { text: 'Version' }), h('dd', { text: info.version }),
        h('dt', { text: 'Angemeldet als' }), h('dd', { text: currentUser || '–' })));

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

    return [
      head('Verwaltung', 'Bibliothek, Wiedergabe und Zugänge deines ora-music-Servers.',
        button('Abmelden', logoutSelf)),
      h('div', { class: 'panels' }, libraryPanel, speakerPanel, spotifyPanel, serverPanel, pwForm, sessionsPanel),
    ];
  }

  /* ---------- Router ---------- */

  const ROUTES = {
    alben: viewAlbums, album: viewAlbum, interpreten: viewArtists, interpret: viewArtist, titel: viewTracks, ordner: viewFolders,
    suche: viewSearch, warteschlange: viewQueue, spotify: viewSpotify, verwaltung: viewAdmin,
    'sp-album': spView(viewSpAlbum), 'sp-artist': spView(viewSpArtist), 'sp-playlist': spView(viewSpPlaylist),
  };
  let routeToken = 0;
  let currentRoute = '';

  function parseHash() {
    const raw = location.hash.replace(/^#\/?/, '');
    const [name, ...rest] = raw.split('/');
    let arg = rest.join('/');
    try { arg = decodeURIComponent(arg); } catch { /* ungültige Kodierung */ }
    return { name: ROUTES[name] ? name : 'alben', arg };
  }

  async function route({ focus = false } = {}) {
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
    const spArea = name === 'spotify' || name.startsWith('sp-');
    $('#search').placeholder = spArea ? 'Bei Spotify suchen: Titel, Künstler, Alben, Playlists' : 'Titel, Interpret oder Album suchen';
    $('label[for=search]').textContent = spArea ? 'Bei Spotify suchen' : 'Bibliothek durchsuchen';
    if (name !== 'suche') $('#search').value = name === 'spotify' ? spLast.q : '';
    const token = ++routeToken;
    view.replaceChildren(h('p', { class: 'loading', text: 'Lade …' }));
    try {
      const content = await ROUTES[name](arg);
      if (token !== routeToken) return;
      view.replaceChildren();
      append(view, [content]);
      markPlaying();
    } catch (err) {
      if (token !== routeToken || err.status === 401) return;
      view.replaceChildren(head(err.status === 404 ? 'Nicht gefunden' : 'Das hat nicht geklappt'),
        h('p', { class: 'form-error', text: err.message }),
        h('a', { class: 'button', href: '#/alben', text: 'Zu den Alben' }));
    }
    view.scrollTop = 0;
    window.scrollTo(0, 0);
    if (focus) view.focus({ preventScroll: true });
  }

  /* Warteschlangen-Ansicht neu aufbauen, wenn sich Inhalt oder Ziel ändern; sonst nur Markierung setzen */
  let queueSignature = '';
  function queueChanged() {
    const signature = `${P.target}|${P.queue.join()}`;
    if (signature !== queueSignature) {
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

  function showLogin() {
    clearInterval(pollTimer);
    clearInterval(viewTimer);
    pollTimer = viewTimer = null;
    audio.pause();
    spotifyDisconnect();
    $('#shell').hidden = true;
    $('#login').hidden = false;
    $('#login-pass').value = '';
    document.title = 'Anmelden | ora-music';
    setTimeout(() => ($('#login-user').value ? $('#login-pass') : $('#login-user')).focus(), 0);
  }

  async function startApp(username) {
    currentUser = username;
    $('#login').hidden = true;
    $('#shell').hidden = false;
    try {
      const info = await api('/api/info');
      P.serverAvailable = info.server_speaker.available;
      P.serverReason = info.server_speaker.reason;
    } catch { P.serverAvailable = false; }
    updateTargetOption();
    if (!started) {
      started = true;
      restore();
      if (P.target === 'server' && !P.serverAvailable) P.target = 'browser';
      targetSelect.value = P.target;
      audio.volume = P.volume / 100;
      if (P.target === 'browser' && P.queue.length) {
        try {
          const gone = await ensureTracks([P.queue[P.index]]);
          if (gone.size) { P.queue.splice(P.index, 1); P.index = Math.min(P.index, P.queue.length - 1); P.position = 0; }
        } catch { /* später erneut */ }
      }
      setupPlayer();
      window.addEventListener('hashchange', () => route({ focus: true }));
    }
    schedulePoll();
    renderPlayer();
    api('/api/spotify/status').then((status) => {
      SP.status = status;
      if (status.connected && status.streaming) spotifyInit();
    }, () => {});
    await route();
  }

  function updateTargetOption() {
    const option = targetSelect.querySelector('option[value=server]');
    option.disabled = !P.serverAvailable;
    option.textContent = P.serverAvailable ? 'Server-Lautsprecher' : 'Server-Lautsprecher (nicht verfügbar)';
    if (!P.serverAvailable && P.target === 'server') {
      P.target = 'browser';
      targetSelect.value = 'browser';
      schedulePoll();
    }
  }

  async function logoutSelf() {
    try { await api('/api/auth/logout', { method: 'POST' }); } catch (err) { if (err.status !== 401) { fail(err); return; } }
    stopBrowser();
    currentUser = null;
    showLogin();
    toast('Du bist abgemeldet.');
  }

  $('#login-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const error = $('#login-error');
    const username = $('#login-user').value.trim();
    const password = $('#login-pass').value;
    error.textContent = '';
    if (!username || !password) { error.textContent = 'Gib Benutzername und Passwort ein.'; return; }
    const submit = $('#login-form button[type=submit]');
    submit.disabled = true;
    try {
      const result = await api('/api/auth/session', { method: 'POST', body: { username, password, device_name: browserName() } });
      $('#login-pass').value = '';
      await startApp(result.username);
    } catch (err) {
      error.textContent = err.message;
      $('#login-pass').select();
    } finally { submit.disabled = false; }
  });

  /* Suche: Enter springt zur Suche, Tippen aktualisiert sie nach kurzer Pause */
  let searchTimer;
  const inSpotify = () => currentRoute === 'spotify' || currentRoute.startsWith('sp-');
  function spotifySearch(q, now) {
    spLast.q = q;
    if (currentRoute === 'spotify' && spSearch && spSearch.alive()) { if (now) spSearch.now(); else spSearch.later(); }
    else if (q.length >= 2) searchTimer = setTimeout(() => { location.hash = '#/spotify'; }, now ? 0 : 350);
  }
  $('#search-form').addEventListener('submit', (event) => {
    event.preventDefault();
    clearTimeout(searchTimer);
    const q = $('#search').value.trim();
    if (inSpotify()) spotifySearch(q, true);
    else if (q) location.hash = '#/suche/' + encodeURIComponent(q);
  });
  $('#search').addEventListener('input', () => {
    clearTimeout(searchTimer);
    const q = $('#search').value.trim();
    if (inSpotify()) { spotifySearch(q, false); return; }
    if (q.length < 2) return;
    searchTimer = setTimeout(() => {
      const target = '#/suche/' + encodeURIComponent(q);
      if (location.hash === target) return;
      if (currentRoute === 'suche') { history.replaceState(null, '', target); route(); } else location.hash = target;
    }, 350);
  });

  /* Start */
  api('/api/auth/me').then((me) => startApp(me.username), (err) => {
    if (err.status !== 401) {
      showLogin();
      $('#login-error').textContent = err.message;
    }
  });
})();
