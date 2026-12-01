// Pure mixing logic: no DOM, no network. Runs in the browser and in Node (for tests).

/** Cryptographically-strong random int in [0, n). Falls back to Math.random. */
export function randInt(n, rng) {
  if (rng) return Math.floor(rng() * n);
  const c = globalThis.crypto;
  if (c && c.getRandomValues) {
    const buf = new Uint32Array(1);
    c.getRandomValues(buf);
    return buf[0] % n;
  }
  return Math.floor(Math.random() * n);
}

export function shuffleInPlace(arr, rng) {
  for (let i = arr.length - 1; i > 0; i--) {
    const j = randInt(i + 1, rng);
    [arr[i], arr[j]] = [arr[j], arr[i]];
  }
  return arr;
}

// Strip version noise so "Song - Remastered 2011" == "Song" and "Song (feat. X)" == "Song".
const TITLE_NOISE = [
  /\s*[-–—]\s*(\d{4}\s*)?(remaster(ed)?|re-?master(ed)?|mono|stereo|single|radio|album|original|explicit|clean|live|acoustic|edit|version|mix|remix|deluxe|bonus)\b.*$/i,
  /\s*[([](feat\.?|ft\.?|with|featuring)\s[^)\]]*[)\]]/gi,
  /\s*[([][^)\]]*(remaster(ed)?|version|edit|mono|stereo|explicit|deluxe|bonus)[^)\]]*[)\]]/gi,
];

export function normaliseTitle(title = '') {
  let t = title;
  for (const re of TITLE_NOISE) t = t.replace(re, '');
  return t
    .normalize('NFKD').replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/&/g, 'and')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

export function normaliseArtist(name = '') {
  return name
    .normalize('NFKD').replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/^the\s+/, '')
    .replace(/&/g, 'and')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

/**
 * Merge tracks from several sources and remove duplicates.
 * @param {Array<{mate:string, tracks:Array<Track>}>} sources
 *   Track = { id, uri, name, artists:[{id,name}], isrc?, durationMs? }
 * @returns {{tracks: Array<Track & {pickedBy:string[]}>, duplicatesRemoved:number, inputCount:number}}
 */
export function mergeAndDedupe(sources) {
  const out = [];
  const byKey = new Map(); // any identity key -> merged track
  let inputCount = 0;

  for (const { mate, tracks } of sources) {
    for (const t of tracks) {
      inputCount++;
      const keys = identityKeys(t);
      let existing = null;
      for (const k of keys) {
        if (byKey.has(k)) { existing = byKey.get(k); break; }
      }
      if (existing) {
        if (!existing.pickedBy.includes(mate)) existing.pickedBy.push(mate);
        for (const k of keys) if (!byKey.has(k)) byKey.set(k, existing);
        continue;
      }
      const merged = { ...t, pickedBy: [mate] };
      out.push(merged);
      for (const k of keys) byKey.set(k, merged);
    }
  }
  return { tracks: out, duplicatesRemoved: inputCount - out.length, inputCount };
}

export function identityKeys(t) {
  const keys = [];
  if (t.id) keys.push('id:' + t.id);
  if (t.isrc) keys.push('isrc:' + t.isrc.toUpperCase());
  const artist = normaliseArtist(t.artists?.[0]?.name);
  const title = normaliseTitle(t.name);
  if (artist && title) keys.push('nt:' + artist + '|' + title);
  return keys;
}

function artistKeys(t) {
  return (t.artists || []).map(a => a.id || normaliseArtist(a.name)).filter(Boolean);
}

export const CROWD_FAVOURITES = '★ Crowd favourites';

/**
 * Smart shuffle:
 *  - Each mate's picks (and the crowd favourites as their own group) are spread
 *    evenly across the whole playlist.
 *  - No artist repeats within `artistGap` songs (relaxed automatically only if impossible).
 * @returns {{order: Track[], relaxations:number}}
 */
export function smartShuffle(tracks, { artistGap = 10, spreadMates = true, rng } = {}) {
  const groups = new Map();
  for (const t of tracks) {
    const g = !spreadMates ? 'all' : (t.pickedBy?.length > 1 ? CROWD_FAVOURITES : (t.pickedBy?.[0] ?? '?'));
    if (!groups.has(g)) groups.set(g, []);
    groups.get(g).push(t);
  }
  for (const list of groups.values()) shuffleInPlace(list, rng);

  const total = tracks.length;
  const state = [...groups.entries()].map(([name, queue]) => ({
    name, queue, size: queue.length, placed: 0,
    tiebreak: randInt(1e9, rng),
  }));

  const remaining = new Map(); // artist key -> songs still to place
  for (const t of tracks) for (const k of artistKeys(t)) remaining.set(k, (remaining.get(k) || 0) + 1);

  const order = [];
  const recent = []; // artist-key arrays for the last `artistGap` songs
  let relaxations = 0;

  const blocked = (t, gap) => {
    if (gap <= 0) return false;
    const window = recent.slice(-gap);
    const keys = artistKeys(t);
    return window.some(ks => ks.some(k => keys.includes(k)));
  };

  while (order.length < total) {
    // Groups ordered by who is most "due": the ideal position of their next song.
    const candidates = state
      .filter(s => s.queue.length)
      .sort((a, b) => {
        const da = ((a.placed + 0.5) / a.size) * total;
        const db = ((b.placed + 0.5) / b.size) * total;
        return da - db || a.tiebreak - b.tiebreak;
      });

    const slotsLeft = total - order.length;
    // "Pressure": how much of the remaining playlist an artist needs to stay spaced out.
    const pressure = t => Math.max(0, ...artistKeys(t).map(k => (remaining.get(k) || 0))) * (artistGap + 1) / slotsLeft;

    let picked = null;
    for (let gap = artistGap; gap >= 0 && !picked; gap--) {
      for (const g of candidates) {
        let idx = -1, best = -1;
        for (let i = 0; i < g.queue.length; i++) {
          const t = g.queue[i];
          if (blocked(t, gap)) continue;
          if (idx === -1) { idx = i; best = pressure(t); continue; }
          const p = pressure(t);
          // Queue is already shuffled, so the first free track is a random pick; only override
          // it for an artist that's at risk of running out of room to stay spaced.
          if (p > 0.6 && p > best) { idx = i; best = p; }
        }
        if (idx !== -1) {
          picked = { g, idx };
          break;
        }
      }
      if (!picked) relaxations++;
    }

    const [track] = picked.g.queue.splice(picked.idx, 1);
    picked.g.placed++;
    for (const k of artistKeys(track)) remaining.set(k, remaining.get(k) - 1);
    order.push(track);
    recent.push(artistKeys(track));
    if (recent.length > artistGap) recent.shift();
  }

  return { order, relaxations };
}

/** Quality report for a finished order. */
export function analyse(order, artistGap = 10) {
  let artistClashes = 0;
  for (let i = 0; i < order.length; i++) {
    const keys = artistKeys(order[i]);
    for (let j = Math.max(0, i - artistGap); j < i; j++) {
      if (artistKeys(order[j]).some(k => keys.includes(k))) { artistClashes++; break; }
    }
  }
  let longestMateRun = 0, run = 0, prev = null;
  for (const t of order) {
    const m = t.pickedBy?.length > 1 ? CROWD_FAVOURITES : t.pickedBy?.[0];
    run = m === prev ? run + 1 : 1;
    prev = m;
    longestMateRun = Math.max(longestMateRun, run);
  }
  const durationMs = order.reduce((s, t) => s + (t.durationMs || 0), 0);
  return { artistClashes, longestMateRun, durationMs };
}
