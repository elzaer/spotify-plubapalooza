import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mergeAndDedupe, smartShuffle, analyse, normaliseTitle, CROWD_FAVOURITES } from '../js/mixer.js';

// Deterministic RNG for reproducible tests.
function mulberry32(a) {
  return () => {
    a |= 0; a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const track = (id, name, artist, extra = {}) => ({
  id, uri: 'spotify:track:' + id, name, artists: [{ id: 'a_' + artist, name: artist }], durationMs: 200000, ...extra,
});

test('normaliseTitle strips version noise', () => {
  assert.equal(normaliseTitle('Wonderwall - Remastered 2014'), 'wonderwall');
  assert.equal(normaliseTitle("Don't Stop Me Now (feat. Someone)"), 'don t stop me now');
  assert.equal(normaliseTitle('Song (2011 Remaster)'), 'song');
  assert.equal(normaliseTitle('Live Forever - Live'), 'live forever');
});

test('dedupe by id, ISRC and artist+title, tracking who picked it', () => {
  const { tracks, duplicatesRemoved } = mergeAndDedupe([
    { mate: 'Ann', tracks: [track('1', 'Song A', 'X'), track('2', 'Song B', 'Y', { isrc: 'AU123' })] },
    { mate: 'Ben', tracks: [
      track('1', 'Song A', 'X'),                          // same id
      track('9', 'Song B (Deluxe)', 'Y2', { isrc: 'au123' }), // same ISRC
      track('8', 'Song A - 2011 Remaster', 'X'),          // same artist+title
      track('3', 'Song C', 'Z'),
    ] },
  ]);
  assert.equal(tracks.length, 3);
  assert.equal(duplicatesRemoved, 3);
  assert.deepEqual(tracks.find(t => t.id === '1').pickedBy, ['Ann', 'Ben']);
  assert.deepEqual(tracks.find(t => t.id === '2').pickedBy, ['Ann', 'Ben']);
  assert.deepEqual(tracks.find(t => t.id === '3').pickedBy, ['Ben']);
});

function campScenario(seed) {
  const rng = mulberry32(seed);
  const mates = ['Ann', 'Ben', 'Cal', 'Dee'];
  // 120 artists; popular ones get picked a lot, by multiple mates.
  const sources = mates.map(m => ({ mate: m, tracks: [] }));
  let nextId = 0;
  const shared = Array.from({ length: 40 }, (_, i) => track('s' + i, 'Shared ' + i, 'Artist' + (i % 30)));
  for (const s of sources) {
    const picks = new Set();
    while (picks.size < 12) picks.add(Math.floor(rng() * shared.length));
    for (const p of picks) s.tracks.push(shared[p]);
    while (s.tracks.length < 100) {
      const artist = rng() < 0.3 ? 'Artist' + Math.floor(rng() * 10) : 'Artist' + Math.floor(rng() * 120);
      s.tracks.push(track('t' + nextId++, 'Track ' + nextId, artist));
    }
  }
  return { sources, rng };
}

test('every song appears exactly once', () => {
  const { sources, rng } = campScenario(1);
  const { tracks } = mergeAndDedupe(sources);
  const { order } = smartShuffle(tracks, { rng });
  assert.equal(order.length, tracks.length);
  assert.equal(new Set(order.map(t => t.id)).size, tracks.length);
});

test('artist gap and mate spread hold across many seeds', () => {
  for (let seed = 1; seed <= 200; seed++) {
    const { sources, rng } = campScenario(seed);
    const { tracks } = mergeAndDedupe(sources);
    const { order } = smartShuffle(tracks, { artistGap: 10, rng });
    const a = analyse(order, 10);
    // A few clashes can be unavoidable for very prolific artists near the end, but should be rare.
    assert.ok(a.artistClashes <= 1, `seed ${seed}: ${a.artistClashes} artist clashes`);
    assert.ok(a.longestMateRun <= 2, `seed ${seed}: run of ${a.longestMateRun} from one mate`);

    // Each mate's picks should be spread: their mean position close to the middle.
    for (const m of ['Ann', 'Ben', 'Cal', 'Dee', CROWD_FAVOURITES]) {
      const pos = order.map((t, i) => [t, i]).filter(([t]) => (t.pickedBy.length > 1 ? CROWD_FAVOURITES : t.pickedBy[0]) === m).map(([, i]) => i);
      const mean = pos.reduce((s, x) => s + x, 0) / pos.length;
      assert.ok(Math.abs(mean / order.length - 0.5) < 0.1, `seed ${seed}: ${m} bunched (mean pos ${(mean / order.length).toFixed(2)})`);
    }
  }
});

test('re-rolls give different orders', () => {
  const { sources } = campScenario(3);
  const { tracks } = mergeAndDedupe(sources);
  const a = smartShuffle(tracks).order.map(t => t.id).join();
  const b = smartShuffle(tracks).order.map(t => t.id).join();
  assert.notEqual(a, b);
});

test('impossible artist gap relaxes instead of failing', () => {
  const tracks = Array.from({ length: 20 }, (_, i) => ({ ...track('x' + i, 'S' + i, 'OnlyArtist'), pickedBy: ['Ann'] }));
  const { order } = smartShuffle(tracks, { artistGap: 10 });
  assert.equal(order.length, 20);
});
