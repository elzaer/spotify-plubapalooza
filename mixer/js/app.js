import * as sp from './spotify.js';
import { mergeAndDedupe, smartShuffle, analyse, CROWD_FAVOURITES } from './mixer.js';

const $ = sel => document.querySelector(sel);
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

const state = {
  me: null,
  playlists: [],                 // from /me/playlists, plus pasted ones
  selected: new Map(),           // playlistId -> mate name
  trackCache: new Map(),         // playlistId -> {tracks, skipped}
  merged: null,                  // result of mergeAndDedupe
  order: [],
};

function showError(err) {
  console.error(err);
  const box = $('#error');
  let msg = err?.message || String(err);
  if (err?.status === 403) msg += '\n\nSpotify only lets this app read playlists you own or collaborate on, and this one was shared with you. Make your own copy in the Spotify app:'
    + '\n  1. Open the playlist in Spotify (desktop is easiest).'
    + '\n  2. Click any song, then press Ctrl+A (Cmd+A on Mac) to select them all.'
    + '\n  3. Right-click → Add to playlist → New playlist.'
    + '\n  4. Come back here and refresh the page. Pick the new copy instead of the shared one.';
  box.textContent = msg;
  box.hidden = false;
}
const clearError = () => { $('#error').hidden = true; };

function fmtDuration(ms) {
  const h = Math.floor(ms / 3.6e6), m = Math.round((ms % 3.6e6) / 6e4);
  return h ? `${h}h ${m}m` : `${m}m`;
}
const fmtTime = ms => `${Math.floor(ms / 60000)}:${String(Math.floor(ms / 1000) % 60).padStart(2, '0')}`;

// ---------- Playlists ----------
// Development Mode only lets us read the songs in playlists we own or collaborate on.
// `collaborative` is the best signal we get. It doesn't prove we were added, but the 403 message covers that case.
const canRead = p => p.ownerId === state.me?.id || p.collaborative;
const spotifyUrl = id => `https://open.spotify.com/playlist/${id}`;

function renderPlaylists() {
  const f = $('#filter').value.toLowerCase();
  const matches = state.playlists.filter(p => !f || p.name.toLowerCase().includes(f) || p.owner.toLowerCase().includes(f));
  const list = matches.filter(canRead);
  renderShared(matches.filter(p => !canRead(p)), f);
  updateMixButton();
  if (!list.length) { $('#playlists').innerHTML = `<p class="hint">${f ? 'No playlists you can merge match.' : 'No playlists you own or collaborate on yet.'}</p>`; return; }
  $('#playlists').innerHTML = list.map(p => {
    const sel = state.selected.has(p.id);
    return `<div class="pl ${sel ? 'selected' : ''}" data-id="${p.id}">
      <input type="checkbox" ${sel ? 'checked' : ''} aria-label="Use ${esc(p.name)}">
      ${p.image ? `<img src="${esc(p.image)}" alt="">` : '<div class="noimg"></div>'}
      <div class="meta">${esc(p.name)}<small>by ${esc(p.owner)}${p.collaborative ? ' · collaborative' : ''}${p.count != null ? ` · ${p.count} songs` : ''}</small></div>
      <input type="text" class="mate" placeholder="Mate's name" value="${esc(state.selected.get(p.id) ?? '')}" ${sel ? '' : 'disabled'}>
    </div>`;
  }).join('');
}

function renderShared(list, filtering) {
  const total = state.playlists.filter(p => !canRead(p)).length;
  $('#shared-wrap').hidden = !total;
  $('#shared-count').textContent = filtering ? `${list.length} of ${total}` : total;
  $('#shared').innerHTML = list.length ? list.map(p => `<div class="pl shared-row">
      ${p.image ? `<img src="${esc(p.image)}" alt="">` : '<div class="noimg"></div>'}
      <div class="meta">${esc(p.name)}<small>by ${esc(p.owner)}${p.count != null ? ` · ${p.count} songs` : ''}</small></div>
      <a href="${esc(spotifyUrl(p.id))}" target="_blank" rel="noopener">Open in Spotify</a>
    </div>`).join('') : '<p class="hint">No shared playlists match.</p>';
}

function defaultMateName(p) {
  return p.ownerId === state.me?.id ? '' : p.owner;
}

$('#playlists').addEventListener('change', e => {
  const row = e.target.closest('.pl'); if (!row) return;
  const id = row.dataset.id;
  if (e.target.type === 'checkbox') {
    if (e.target.checked) state.selected.set(id, defaultMateName(state.playlists.find(p => p.id === id)));
    else state.selected.delete(id);
    renderPlaylists();
    if (e.target.checked) row.parentElement.querySelector(`[data-id="${id}"] .mate`)?.focus();
  }
});
$('#playlists').addEventListener('input', e => {
  if (!e.target.classList.contains('mate')) return;
  state.selected.set(e.target.closest('.pl').dataset.id, e.target.value);
  updateMixButton();
});
$('#filter').addEventListener('input', renderPlaylists);

$('#paste-btn').addEventListener('click', async () => {
  clearError();
  const id = sp.parsePlaylistId($('#paste-url').value);
  if (!id) return showError(new Error("That doesn't look like a Spotify playlist link."));
  try {
    if (!state.playlists.some(p => p.id === id)) state.playlists.unshift(await sp.getPlaylist(id));
    const p = state.playlists.find(p => p.id === id);
    $('#paste-url').value = '';
    $('#filter').value = '';
    if (canRead(p)) state.selected.set(id, defaultMateName(p));
    else $('#shared-wrap').open = true;
    renderPlaylists();
    if (!canRead(p)) showError(new Error(`"${p.name}" belongs to ${p.owner}, so the mixer can't read it. It's in the "Shared with you" list below with the steps to make your own copy.`));
  } catch (err) { showError(err); }
});

function updateMixButton() {
  const names = [...state.selected.values()];
  $('#mix-btn').disabled = !names.length || names.some(n => !n.trim());
  $('#mix-status').textContent = names.length
    ? (names.some(n => !n.trim()) ? 'Give every selected playlist a mate name.' : `${names.length} playlist${names.length > 1 ? 's' : ''} selected`)
    : '';
}

// ---------- Mix ----------
$('#mix-btn').addEventListener('click', async () => {
  clearError();
  $('#mix-btn').disabled = true;
  try {
    const sources = [];
    let skipped = 0;
    for (const [id, mate] of state.selected) {
      const p = state.playlists.find(p => p.id === id);
      $('#mix-status').textContent = `Loading "${p?.name ?? id}"…`;
      if (!state.trackCache.has(id)) state.trackCache.set(id, await sp.getPlaylistTracks(id));
      const { tracks, skipped: s } = state.trackCache.get(id);
      skipped += s;
      sources.push({ mate: mate.trim(), tracks });
    }
    state.merged = mergeAndDedupe(sources);
    state.merged.skipped = skipped;
    $('#mix-status').textContent = '';
    reroll();
    $('#result').hidden = false;
    $('#result').scrollIntoView({ behavior: 'smooth' });
  } catch (err) { showError(err); $('#mix-status').textContent = ''; }
  updateMixButton();
});

function settings() {
  return { artistGap: Math.max(0, Number($('#gap').value) || 0), spreadMates: $('#spread').checked };
}

function reroll() {
  const opts = settings();
  state.order = smartShuffle(state.merged.tracks, opts).order;
  renderResult(opts);
  $('#create-status').textContent = '';
  $('#create-status').className = 'status';
}
$('#reroll-btn').addEventListener('click', reroll);
$('#gap').addEventListener('change', () => state.merged && reroll());
$('#spread').addEventListener('change', () => state.merged && reroll());

function renderResult(opts) {
  const { merged, order } = state;
  const a = analyse(order, opts.artistGap);
  const perMate = new Map();
  let favs = 0;
  for (const t of merged.tracks) {
    if (t.pickedBy.length > 1) favs++;
    for (const m of t.pickedBy) perMate.set(m, (perMate.get(m) || 0) + 1);
  }
  $('#stats').innerHTML = [
    ['Songs in', merged.inputCount],
    ['Duplicates removed', merged.duplicatesRemoved],
    ['Final playlist', order.length],
    ['Run time', fmtDuration(a.durationMs)],
    ['Crowd favourites', favs],
    [`Artist repeats < ${opts.artistGap} apart`, a.artistClashes],
  ].map(([label, v]) => `<div class="stat"><b>${v}</b><span>${esc(label)}</span></div>`).join('')
    + `<div class="mates">Picks per mate: ${[...perMate].map(([m, n]) => `<span class="chip">${esc(m)} · ${n}</span>`).join('')}`
    + (merged.skipped ? ` · ${merged.skipped} local files/podcasts skipped` : '') + `</div>`;

  $('#preview tbody').innerHTML = order.map((t, i) => {
    const fav = t.pickedBy.length > 1;
    return `<tr class="${fav ? 'fav' : ''}"><td>${i + 1}</td><td>${esc(t.name)}</td><td>${esc(t.artists.map(x => x.name).join(', '))}</td>
      <td>${fav ? '★ ' : ''}${esc(t.pickedBy.join(', '))}</td><td>${fmtTime(t.durationMs || 0)}</td></tr>`;
  }).join('');
}

// ---------- Output ----------
$('#create-btn').addEventListener('click', async () => {
  clearError();
  const name = $('#pl-name').value.trim() || 'Campapalooza';
  const status = $('#create-status');
  $('#create-btn').disabled = true;
  try {
    status.textContent = 'Creating playlist…';
    const mates = [...new Set(state.order.flatMap(t => t.pickedBy))].join(', ');
    const pl = await sp.createPlaylist(name, `Mixed by Campapalooza Mixer. Picks from ${mates}. Play with shuffle OFF.`);
    await sp.addTracks(pl.id, state.order.map(t => t.uri), (n, total) => { status.textContent = `Adding songs… ${n}/${total}`; });
    downloadPicks();
    status.className = 'status ok';
    status.innerHTML = `✅ Created "${esc(name)}" with ${state.order.length} songs (picks file downloaded for the reveal). <a href="${esc(pl.external_urls?.spotify || `https://open.spotify.com/playlist/${pl.id}`)}" target="_blank" rel="noopener">Open in Spotify</a>. Download it on your phone and play with shuffle off.`;
  } catch (err) { showError(err); status.textContent = ''; }
  $('#create-btn').disabled = false;
});

// "Who picked it?" file for the phone app's after-song reveal. Holds no Spotify credentials,
// just title/artist/picker per song, so the app can match songs offline.
function downloadPicks() {
  const data = {
    format: 'campapalooza-picks',
    version: 1,
    playlist: $('#pl-name').value.trim() || 'Campapalooza',
    created: new Date().toISOString(),
    mates: [...new Set(state.order.flatMap(t => t.pickedBy))],
    tracks: state.order.map(t => ({
      title: t.name,
      artists: t.artists.map(a => a.name),
      uri: t.uri,
      pickedBy: t.pickedBy,
    })),
  };
  const blob = new Blob([JSON.stringify(data, null, 1)], { type: 'application/json' });
  const a = Object.assign(document.createElement('a'), { href: URL.createObjectURL(blob), download: 'campapalooza-picks.json' });
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}
$('#picks-btn').addEventListener('click', downloadPicks);

$('#csv-btn').addEventListener('click', () => {
  const q = v => `"${String(v ?? '').replace(/"/g, '""')}"`;
  const rows = [['#', 'Song', 'Artist', 'Picked by', 'Spotify URI']]
    .concat(state.order.map((t, i) => [i + 1, t.name, t.artists.map(a => a.name).join(', '), t.pickedBy.join(' & '), t.uri]));
  const blob = new Blob([rows.map(r => r.map(q).join(',')).join('\n')], { type: 'text/csv' });
  const a = Object.assign(document.createElement('a'), { href: URL.createObjectURL(blob), download: `${$('#pl-name').value || 'campapalooza'}.csv` });
  a.click();
  URL.revokeObjectURL(a.href);
});

// ---------- Boot ----------
async function boot() {
  $('#pl-name').value = `Campapalooza ${new Date().getFullYear()}`;
  $('#login-btn').addEventListener('click', () => sp.login().catch(showError));
  try {
    let CONFIG;
    try { ({ CONFIG } = await import('./config.js')); }
    catch { throw new Error('Missing mixer/js/config.js. Copy config.example.js to config.js and add your Client ID.'); }
    if (!CONFIG.clientId || CONFIG.clientId.startsWith('PASTE')) throw new Error('Add your Spotify Client ID to mixer/js/config.js.');
    sp.configure(CONFIG);
    if (!await sp.handleRedirect()) { $('#login-view').hidden = false; return; }
    state.me = await sp.getMe();
    $('#who').innerHTML = `Signed in as <b>${esc(state.me.display_name || state.me.id)}</b> <button id="logout">Sign out</button>`;
    $('#logout').onclick = () => { sp.logout(); location.reload(); };
    $('#app-view').hidden = false;
    state.playlists = await sp.getMyPlaylists();
    renderPlaylists();
  } catch (err) {
    showError(err);
    if (!state.me && !/config\.js/.test(err.message)) $('#login-view').hidden = false;
  }
}
boot();
