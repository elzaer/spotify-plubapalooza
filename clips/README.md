# 🎙️ Clip builder

Turns the scripts in `clips/clips.toml` into finished audio clips for the Campapalooza Clips app.

> **`clips.toml` is git-ignored.** The repo is public and the chat facts are personal, so the real scripts only live on your machine. The repo has [`clips.example.toml`](clips.example.toml) as a template: `cp clips/clips.example.toml clips/clips.toml`. Back up your `clips.toml` somewhere safe, because git won't.

| Type | Shape | How many |
|---|---|---|
| **Lions Quiz** | 🚨 siren → "Lions quiz time!" → question → ⏱️ 20 s ticking clock → "Time's up! The answer is…" → answer (about 40–50 s) | 20 |
| **Beer Run** | 📯 air horn → **your own recording** of the line (about 8–12 s) | 15 (+5 benched drafts) |
| **Grand Final** | the raw audio only, no voice | 3–5 |
| **Reveal** | pieces of the after-song "who picked it?": 3 lead-ins, crowd-favourite lead-in, "and", one name per mate, in the narrator's voice. The app strings them together | 9 |
| **Chat Facts** | 🔔 chime → "Campapalooza fun fact!…" (about 8–15 s) | from the Messenger export |

Every quiz answer was checked against the club's records on AFL Tables, Wikipedia or afl.com.au. Each question has a `source` link in `clips.example.toml`, so you can check anything that gets argued about at camp.

## One-time setup
1. **ffmpeg:** `sudo apt install ffmpeg`. Python 3.11+ is all else you need; there's nothing to pip install.
2. **ElevenLabs account:** <https://elevenlabs.io>.
   - **Credits:** the **free plan (10k a month) is enough.** The quiz is about 4.2k and 30 chat facts about 3.6k, which leaves about 2k for retakes. That works because lines repeated in every clip ("Lions quiz time!", "Time's up! The answer is…", "Campapalooza fun fact!") are generated once and reused, the beer runs are your own recordings, and the sound effects are your own files. You'd only need Starter ($6) to clone a mate's voice.
   - **API key:** Profile → *API keys* → create one.
3. **Sound effects:** put your own files in `clips/sfx/`, named by what they are, in any audio format:
   - `siren` (needed for the quiz)
   - `tick` (needed for the quiz: a ticking clock; it's looped or trimmed to 20 s)
   - `airhorn` (optional, plays before beer runs)
   - `chime` (optional, plays before chat facts)

   Freesound.org and Pixabay have free ones. If you set `generate_sfx = true` in `clips.toml`, ElevenLabs makes any that are missing (this uses credits).
4. **Record the beer runs:** read each line from `clips.toml` (or the tracker) and save it as `clips/samples/beer/<id>.m4a`, e.g. `b02-snake.m4a`. Any format is fine. Clips without a recording yet are just skipped. Want the AI to read them after all? Set `beer_source = "ai"`.
5. **Pick voices:** go to **Voices → Voice Library**, find voices you like (search "announcer", "sports commentator", "Australian"), and add them to *My Voices*. Copy each voice ID into `[voices]` in `clips.toml`. You need three: `quizmaster`, `hype` and `narrator`. They can all be the same voice.

## Build
```bash
export ELEVENLABS_API_KEY=sk_...
python3 clips/build.py --list      # what will be built, AI vs recorded, and roughly how many credits
python3 clips/build.py --fake      # free dry run: beeps stand in for voices, to check timing
python3 clips/build.py --only q01  # try ONE clip first and listen to it
python3 clips/build.py             # build the rest
```
- Output goes to `clips/out/`, named like `Lions Quiz - q01-highest-score.m4a`.
- Each voice line and sound effect is **generated once and cached**. Re-running only spends credits on lines you've changed. Use `--force` to rebuild everything.
- **Hand editing:** `--stems` also saves every piece of each clip (siren, each voice line, clock, recording) as separate .wav files in `clips/out/stems/<id>/`. Open them in Audacity to stitch or tweak a clip yourself. Drop the result in `clips/samples/` as a `[[sample]]` entry (with the right `category`), and it gets the same fades and volume matching as everything else.
- If you don't like a generated voice line, delete its file from `clips/.cache/` (or change the text slightly) and rebuild to get a new take.
- All clips are loudness-matched to roughly Spotify's level (−14 LUFS), so they won't blast or vanish between songs.

## Grand Final samples (plain audio)
1. Record or trim the moments and put the files in `clips/samples/`. Any audio format works.
2. Add one entry per moment to `clips.toml`:
   ```toml
   [[sample]]
   id = "gf26-final-siren"
   file = "samples/final-siren-call.wav"
   start = "41:10"   # optional: cut from a longer recording ("m:ss" or seconds)
   end = "41:32"     # optional
   ```
3. Run `python3 clips/build.py --only gf26`. This needs no API key and uses no credits. Each sample gets short fades, so it doesn't click, and is loudness-matched like the other clips.

`clips/samples/` is git-ignored, because the repo is public and broadcast audio shouldn't go on GitHub.

## Tweaking the scripts
- Write numbers out the way they should be said ("two thousand and four", "M C G"). AI voices are inconsistent with digits, especially years.
- **Audio tags** in square brackets steer the delivery, and aren't read aloud: `[excited] [happy] [laughs] [whispers] [mischievously] [sarcastic] [short pause] [long pause] [applause]`. Stick to tags from ElevenLabs' docs; made-up ones can come out as strange noises. CAPS and `!!` make it shoutier.
- Mark a clip `draft = true` to skip it, or use `--drafts` to include drafts.
- Change how all the quiz clips are structured (intro wording, gaps) in `quiz_parts()` in `build.py`.

## Onto the phone
```bash
adb push clips/out/. /sdcard/Download/Campapalooza/
```
In the app: **＋ Add audio files**, then open *Downloads → Campapalooza* and select all. Each clip is filed into its category from the file name, and the **Lions Quiz** and **Chat Facts** categories are created automatically.

Suggested settings in the app: Lions Quiz cooldown **30 min** (quiz clips run about 45 s), Beer Run **60 min**, Grand Final **120 min**, Chat Facts **none**. Set the app to **3–5 songs between clips**.
