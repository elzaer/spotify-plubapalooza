# Camping Tunez: Design & Build Plan (v0.6, 7 Dec 2026)

## What it's for
Four mates each make a 100-song playlist. They're merged into one **Campapalooza** playlist with duplicates removed, and it plays offline at camp. Spotify's shuffle repeats songs, so up to now the order was scrambled by hand and played with shuffle off.

**Deadline: camp trip in about 2 weeks (mid-Dec 2026).**

## Scope for this trip
| # | Feature | Status |
|---|---|---|
| **Core** | Merge 4 playlists, remove duplicates, shuffle well, **play every song exactly once**, offline | ✅ Mixer v1 built (`mixer/`) |
| Stretch | **Clips between songs after 10am** ("BEER RUUUN!!", comedy bits) | ✅ Clips app v1 built (`android/`), needs testing on the S23 |
| ~~Time of day~~ | Dropped. Listening patterns vary too much. Maybe next year. | Parked |

## Core: smart mixer (no custom player needed)
Spotify never repeats a song when one playlist is played straight through with **shuffle off**, and that's also its most reliable offline mode. So the mixer only has to get the order right; Spotify does the playing.
1. **Merge** the 4 source playlists (about 400 songs).
2. **Remove duplicates**: by track ID, then ISRC (the song's unique recording code), then a cleaned-up "artist + title" (strips remaster, feat., live and similar labels). Songs picked by more than one mate become **★ crowd favourites**.
3. **Smart shuffle**: each mate's picks (and the crowd favourites as their own group) spread evenly; no artist within 10 songs of itself (adjustable). Artists with lots of songs get placed first so they can still be spaced out. Uses crypto-quality randomness.
4. **Preview and re-roll**, then **write** the result to "Campapalooza 2026".

Test results: across 300 simulated camps, 0 artist repeats within 10 songs, and never more than 2 songs in a row from one mate.

Implementation: a static site with vanilla ES modules and no build step, using Spotify PKCE sign-in (no backend). Served on `http://127.0.0.1:8080/`.

Spotify Development Mode (Feb 2026 rules): the app owner needs Premium; 1 Client ID; up to 5 users. The app can only read playlists you **own or collaborate on**, so mates add you as a collaborator. Endpoints used: `GET /me/playlists`, `GET /playlists/{id}/items`, `POST /me/playlists`, `POST /playlists/{id}/items` (up to 100 songs per call).

## Stretch: clip player app (Android, offline, no Spotify developer tools)
- **Detects song changes** through Android's media session API (or Spotify's "Device Broadcast Status" setting). Both work offline.
- After 10am, following set rules (e.g. a clip every 5–8 songs, Beer Run at most once an hour), it **plays a clip over Spotify** by temporarily taking audio focus: Spotify pauses, the clip plays, Spotify resumes.
- **Clip library**: categories, time windows, how often each can play. Clips are recorded voice memos.
- Needs testing: that Spotify reliably resumes on the S23. It needs a foreground service, and the app's battery setting set to **Unrestricted** in One UI.
- **As built (v1):** the app reads Spotify's media session through Notification access, then uses pause → clip → `seekTo(0)` + play. That's more precise than taking audio focus, and the new song restarts from 0:00. Clips play at media volume with a LoudnessEnhancer boost (+6 dB by default). Every clip in a category plays once before any repeats. A foreground service (`mediaPlayback`) shows a notification with "Clip now" and "Stop".
- **Install:** Play Protect blocks installing it from the browser or Files app, because sideloaded apps that use Notification access count as high risk. Install over USB with `adb install -r` instead (Developer options → USB debugging; turn Samsung Auto Blocker off while installing).
- **Build:** GitHub Actions runs the unit tests and builds the APK on every push to `android/`, then publishes it to the `clips-latest` release. Install it on the phone from that link. The debug key is committed so updates install over the previous version. No Android Studio is needed. Install and test steps are in `android/README.md`.

## Clip content (`clips/`)
| Category | Shape | Count | App cooldown |
|---|---|---|---|
| Lions Quiz | siren → question → 20 s ticking clock → answer (about 45 s) | 20, each answer checked against AFL Tables, Wikipedia or afl.com.au | 30 min |
| Beer Run | air horn → "BEER RUN!! Whoever…" | 20 | 60 min |
| Chat Facts | chime → "Campapalooza fun fact!…" | about 30, mined from the Messenger group export (pending) | none |

`clips/build.py` reads `clips.toml`, generates the voices and sound effects with ElevenLabs (model `eleven_v4`, documented audio tags only), assembles each clip with ffmpeg, loudness-matches to −14 LUFS, and caches every line so changes only cost credits for what changed. The output files are named `Category - id.m4a`, and the app files them into that category automatically. ElevenLabs Starter ($6 for one month) is enough for the full set.

Messenger export: group chats aren't end-to-end encrypted by default, so they're in the Accounts Center export (JSON, Messages only). They're not in the secure-storage download.

## Build plan (2 weeks)
1. **This week:** Spotify app setup, then the mixer (done), then test with last year's lists, then build the real playlist once the mates' lists are in.
2. **Next week:** the clip player app, then test in airplane mode on the S23.
3. Fallback if the clips aren't ready: the core works on its own.

## Pre-trip checklist
- Download "Campapalooza 2026" in Spotify. **Shuffle off, repeat off.** Test in airplane mode.
- The Spotify app must have been online within the last 30 days.
- Clip app: load the clips and test that Spotify pauses and resumes in airplane mode.

## Decisions
- Dev setup: Linux, comfortable with web and GitHub, new to Android. ✅
- Clips: AI voices (ElevenLabs) for the quiz, beer runs and chat facts, plus any host recordings. ✅
- Time-of-day weighting: dropped. ✅
