// Spotify auth (Authorization Code + PKCE, browser only, no backend) and the Web API calls we need.
// Endpoints follow the Feb 2026 Development Mode rules (/items instead of /tracks, POST /me/playlists).

let CONFIG = { clientId: '', redirectUri: '' };
/** Set clientId / redirectUri (loaded from config.js by app.js). */
export function configure(cfg) { CONFIG = { ...CONFIG, ...cfg }; }

const AUTH_URL = 'https://accounts.spotify.com/authorize';
const TOKEN_URL = 'https://accounts.spotify.com/api/token';
const API = 'https://api.spotify.com/v1';
const SCOPES = [
  'playlist-read-private',
  'playlist-read-collaborative',
  'playlist-modify-private',
  'playlist-modify-public',
].join(' ');

const store = {
  get: k => { try { return localStorage.getItem('ct_' + k); } catch { return null; } },
  set: (k, v) => { try { localStorage.setItem('ct_' + k, v); } catch {} },
  del: k => { try { localStorage.removeItem('ct_' + k); } catch {} },
};

function b64url(bytes) {
  return btoa(String.fromCharCode(...new Uint8Array(bytes)))
    .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function redirectUri() {
  return CONFIG.redirectUri || (location.origin + location.pathname);
}

export async function login() {
  const verifier = b64url(crypto.getRandomValues(new Uint8Array(64)));
  const challenge = b64url(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier)));
  const state = b64url(crypto.getRandomValues(new Uint8Array(16)));
  store.set('verifier', verifier);
  store.set('state', state);
  const params = new URLSearchParams({
    client_id: CONFIG.clientId,
    response_type: 'code',
    redirect_uri: redirectUri(),
    code_challenge_method: 'S256',
    code_challenge: challenge,
    scope: SCOPES,
    state,
  });
  location.assign(`${AUTH_URL}?${params}`);
}

export function logout() {
  ['access', 'refresh', 'expires'].forEach(store.del);
}

/** Call on page load. Completes the redirect if there's a ?code=, returns true if logged in. */
export async function handleRedirect() {
  const q = new URLSearchParams(location.search);
  if (q.get('error')) throw new Error('Spotify login refused: ' + q.get('error'));
  const code = q.get('code');
  if (code) {
    if (q.get('state') !== store.get('state')) throw new Error('Login state mismatch, please try again.');
    await tokenRequest({
      grant_type: 'authorization_code',
      code,
      redirect_uri: redirectUri(),
      code_verifier: store.get('verifier'),
    });
    history.replaceState({}, '', location.pathname);
  }
  return !!store.get('refresh');
}

async function tokenRequest(body) {
  const res = await fetch(TOKEN_URL, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ client_id: CONFIG.clientId, ...body }),
  });
  const data = await res.json();
  if (!res.ok) throw new Error('Token error: ' + (data.error_description || data.error || res.status));
  store.set('access', data.access_token);
  if (data.refresh_token) store.set('refresh', data.refresh_token);
  store.set('expires', String(Date.now() + (data.expires_in - 60) * 1000));
}

async function accessToken() {
  if (Date.now() > Number(store.get('expires') || 0)) {
    await tokenRequest({ grant_type: 'refresh_token', refresh_token: store.get('refresh') });
  }
  return store.get('access');
}

async function api(path, { method = 'GET', body } = {}, attempt = 0) {
  const url = path.startsWith('http') ? path : API + path;
  const res = await fetch(url, {
    method,
    headers: {
      Authorization: 'Bearer ' + await accessToken(),
      ...(body ? { 'Content-Type': 'application/json' } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  if (res.status === 429 && attempt < 5) {
    const wait = Number(res.headers.get('Retry-After') || 2) * 1000;
    await new Promise(r => setTimeout(r, wait));
    return api(path, { method, body }, attempt + 1);
  }
  if (res.status === 204) return null;
  const data = await res.json().catch(() => null);
  if (!res.ok) {
    const msg = data?.error?.message || res.statusText;
    const err = new Error(`Spotify ${res.status} on ${method} ${path.replace(API, '')}: ${msg}`);
    err.status = res.status;
    throw err;
  }
  return data;
}

async function pageAll(firstPath) {
  const items = [];
  let next = firstPath;
  while (next) {
    const page = await api(next);
    items.push(...(page.items || []));
    next = page.next;
  }
  return items;
}

export const getMe = () => api('/me');

/** Playlists in the user's library (owned, followed, collaborative). */
export async function getMyPlaylists() {
  const lists = await pageAll('/me/playlists?limit=50');
  return lists.filter(Boolean).map(p => ({
    id: p.id,
    name: p.name,
    owner: p.owner?.display_name || p.owner?.id || '?',
    ownerId: p.owner?.id,
    collaborative: !!p.collaborative,
    count: p.items?.total ?? p.tracks?.total ?? null,
    image: p.images?.[p.images.length - 1]?.url || p.images?.[0]?.url,
  }));
}

export async function getPlaylist(id) {
  const p = await api(`/playlists/${id}?fields=id,name,owner(id,display_name),collaborative`);
  return { id: p.id, name: p.name, owner: p.owner?.display_name || p.owner?.id, ownerId: p.owner?.id, collaborative: !!p.collaborative };
}

/** All music tracks in a playlist (skips local files, podcasts and unavailable items). */
export async function getPlaylistTracks(id) {
  const entries = await pageAll(`/playlists/${id}/items?limit=50`);
  const tracks = [];
  let skipped = 0;
  for (const e of entries) {
    const t = e?.item ?? e?.track; // `item` after Feb 2026, `track` before
    if (!t || t.type !== 'track' || t.is_local || !t.id) { skipped++; continue; }
    tracks.push({
      id: t.id,
      uri: t.uri,
      name: t.name,
      artists: (t.artists || []).map(a => ({ id: a.id, name: a.name })),
      album: t.album?.name,
      isrc: t.external_ids?.isrc,
      durationMs: t.duration_ms,
      explicit: !!t.explicit,
    });
  }
  return { tracks, skipped };
}

export async function createPlaylist(name, description) {
  return api('/me/playlists', {
    method: 'POST',
    body: { name, description, public: false },
  });
}

/** Adds URIs in order, 100 per request. */
export async function addTracks(playlistId, uris, onProgress) {
  for (let i = 0; i < uris.length; i += 100) {
    await api(`/playlists/${playlistId}/items`, {
      method: 'POST',
      body: { uris: uris.slice(i, i + 100) },
    });
    onProgress?.(Math.min(i + 100, uris.length), uris.length);
  }
}

export function parsePlaylistId(input) {
  const s = input.trim();
  const m = s.match(/playlist[/:]([A-Za-z0-9]{22})/);
  if (m) return m[1];
  if (/^[A-Za-z0-9]{22}$/.test(s)) return s;
  return null;
}
