# 🏕️ Camping Tunez

Tools for **Campapalooza**: four mates each choose 100 songs. The songs get merged, duplicates removed and shuffled properly, then played offline at camp with every song played exactly once.

| Part | What | Status |
|---|---|---|
| [`mixer/`](mixer/) | Static web app: pick the mates' Spotify playlists, then merge, remove duplicates, smart shuffle, and write the result to a new Spotify playlist. Also saves the "who picked what" file for the app's after-song reveal | ✅ v1 |
| [`android/`](android/) | **Campapalooza Clips**: plays "BEER RUUUN!!" style clips between Spotify songs after 10am, offline. [Download the latest APK](https://github.com/elzaer/spotify-plubapalooza/releases/tag/clips-latest) | ✅ v1 |
| [`clips/`](clips/) | **Clip builder**: Lions quiz, beer runs and chat facts, using ElevenLabs voices + ffmpeg. Outputs app-ready, loudness-matched clips | ✅ v1 |

**Why there's no custom player:** Spotify never repeats a song when one playlist is played straight through with **shuffle off**. That's also its most reliable offline mode. So the mixer only has to get the order right; Spotify plays it.

---

## Mixer: setup (about 10 minutes, once)

### 1. Create the Spotify app
1. Go to <https://developer.spotify.com/dashboard> and log in with your **Premium** account. Development Mode now requires Premium on the owner account.
2. **Create app**:
   - Name: `Camping Tunez`
   - Redirect URI: `http://127.0.0.1:8080/` (Spotify doesn't accept `localhost`, so it has to be the loopback IP, with the trailing slash)
   - APIs used: tick **Web API** (add **Android** later, for the clip app)
3. Open the app's **Settings** and copy the **Client ID**. The mixer uses PKCE, so no client secret is needed.
4. *(Optional)* Under **User Management**, add any mate who'll run the mixer themselves. Development Mode allows up to 5 users.

### 2. Run it
```bash
cd mixer
cp js/config.example.js js/config.js     # paste your Client ID into config.js
npm start                                # = python3 -m http.server 8080 --bind 127.0.0.1
```
Open **http://127.0.0.1:8080/**. Use exactly that address, not `localhost`, so it matches the redirect URI.

### 3. Use it
1. **Sign in with Spotify.**
2. Tick each mate's playlist and type whose picks they are. The mate name is filled in from the playlist owner. You can also paste a playlist link.
3. **Load & mix** → check the stats and preview → **Re-roll** if you want a different order.
4. **Create playlist in Spotify.**
5. On your phone: **download** the playlist, set **shuffle OFF and repeat OFF**, then test it in airplane mode before you leave.

### Spotify access gotcha
In Development Mode, Spotify only lets an app read playlists you **own or collaborate on**. Each mate should make their playlist **collaborative and invite you**. Alternatively, open their playlist, select all songs (Ctrl+A in the desktop app), and *Add to playlist → New playlist*. The mixer shows a clear error if it hits a 403.

---

## How the mix works
1. **Merge**: about 400 songs from the four lists.
2. **Remove duplicates**, matching on Spotify track ID, then **ISRC** (a song's unique recording code), then a cleaned-up *artist + title*. Remasters, "(feat. …)", "- Live" and similar are stripped before matching, so the same song on a different album still counts as a duplicate. A song more than one mate picked becomes a **★ crowd favourite**.
3. **Smart shuffle**:
   - Each mate's picks, and the crowd favourites as their own group, are **spread evenly** through the whole playlist.
   - **No artist repeats within 10 songs** (adjustable). Artists with lots of songs get priority before they run out of room.
   - Uses crypto-random numbers, and every re-roll is different.

Tested on 300 simulated camps (4 × 100 songs, overlapping picks, a few artists everyone loves): **0 artist repeats within 10 songs**, and **no more than 2 songs in a row** from one mate.

```bash
cd mixer && npm test   # Node 18+, no dependencies
```

## Layout
```
mixer/
  index.html, styles.css
  js/app.js            UI
  js/spotify.js        PKCE auth + Web API (Feb 2026 Dev Mode endpoints: /me/playlists, /playlists/{id}/items)
  js/mixer.js          pure logic: dedupe + smart shuffle (no DOM, unit tested)
  js/config.example.js copy to config.js (git-ignored)
  test/mixer.test.js
docs/
  design.md            design notes and decisions
```
