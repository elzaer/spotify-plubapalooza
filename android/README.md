# 🔊 Campapalooza Clips (Android)

Plays your clips ("BEER RUUUN!!", stings, shout-outs) **between Spotify songs**. It works fully offline.

## How it works
- Android lets an app with **Notification access** see the "now playing" info and play/pause controls of other apps, the same ones your lock screen uses. That's how the app notices when Spotify moves to a new song. It doesn't need the Spotify developer API, the internet, or any setup on Spotify's side.
- When a clip is due, the app **pauses Spotify → plays the clip → restarts the new song from 0:00**, so no music is lost.
- Clips play through the media volume and output, so they come out of the same Bluetooth speaker as Spotify.

**Rules** (editable in the app)
| Setting | Default |
|---|---|
| Clip hours | 10:00 → 02:00 (wraps past midnight; same start and end = any time) |
| Songs between clips | random, 5–8 |
| Category cooldowns | Beer Run 60 min · Shout-outs 30 min · Stings none |
| Repeats | every clip in a category plays once before any repeats |
| Volume boost | +6 dB (phone recordings are usually quieter than music) |

If a clip is due but every category is still cooling down, the app checks again on the next song.

## Install on the S23 (first time)
1. On the phone, open **<https://github.com/elzaer/spotify-plubapalooza/releases/tag/clips-latest>** and tap `campapalooza-clips.apk`.
2. Open the download. Android will ask to **allow installs from this source** (your browser or My Files). Allow it, then go back and tap **Install**.
   - Google Play Protect may warn about an unknown app. Choose **More details → Install anyway**. It's warning only because the app isn't from the Play Store.
3. Open **Campapalooza Clips** and work through **Setup**:
   - **Notification access → Open →** turn on *Campapalooza Clips*. Samsung shows a scary-sounding warning; that's normal for this permission.
     - If the switch is greyed out ("Restricted setting"): go to *Settings → Apps → Campapalooza Clips → ⋮ (top right) → Allow restricted settings*, then try again. Android does this for apps installed outside the Play Store.
   - **Notifications → Allow**
   - **Battery → Fix → Allow.** Also check *Settings → Apps → Campapalooza Clips → Battery → **Unrestricted***.
4. **Updating:** download the APK from the same link again and install it over the top. Your clips and settings are kept.

## Mix tab (make the playlist on the phone)

The web mixer, built into the app, so you can mix in the car when the last playlist turns up. Needs signal; party mode doesn't.

One-off setup:
1. On [developer.spotify.com/dashboard](https://developer.spotify.com/dashboard) → your app → **Settings → Redirect URIs**, add `campapalooza://callback` (keep the `http://127.0.0.1:8080/` one for the web mixer). Save.
2. In the app's **🎛️ Mix** tab, paste the same **Client ID** the web mixer uses (`mixer/js/config.js`), then **Sign in with Spotify**. The browser bounces back to the app.

Then: tick each mate's playlist (or paste its link), tap their name chip, **Load & mix**, re-roll if you like, **Create playlist in Spotify**. The picks for the reveal load automatically, no file to copy. **Open in Spotify** → download it → shuffle off.

Same rules as the web mixer: you can only read playlists you own or collaborate on.

## Who picked it? (after-song reveal)
After **every song, all day**, the app says who added it: "That one was added by… **Luke!**". A crowd favourite gets "Crowd favourite! That one was picked by… Matt… and Elz!". It's the guessing game: everyone calls their guess while the song plays.

1. **Picks file:** when you create the playlist in the mixer, it downloads `campapalooza-picks.json`. (There's also a *Download picks file* button.) Copy it to the phone (`adb push campapalooza-picks.json /sdcard/Download/`), then in the app: **Who picked it? → Load picks file**.
2. **Reveal audio:** build it with `python3 clips/build.py --only intro,crowd,and,name` and add the `Reveal - …` files with **＋ Add audio files**. The app keeps them out of the normal clip rotation.
3. Press **▶ Test** to hear a reveal for a random song.

How it works: the app matches the song that just ended by title and first artist (ignoring things like "- Remastered"), pauses Spotify, plays the lead-in, a short beat, then the name, then any clip that's due, then restarts the next song from 0:00. Songs it can't match are simply skipped (shown in the log). The mate names in the mixer must match the `[reveal.names]` in `clips.toml`. Case doesn't matter, and "Luke Rogers" matches "Luke".

## Add clips
- Record them with **Samsung Voice Recorder** (or anything else). Any audio format Android plays is fine: m4a, mp3, wav, ogg.
- **Name the files after the category**, e.g. `beer run - chug.m4a` or `shout-outs dave.m4a`, and they'll be sorted automatically. You can change the category in the app later.
- In the app: **＋ Add audio files**, then multi-select. Files are copied into the app, so they still work if you delete the originals.
- Press ▶ on any clip or category to play it straight away (Spotify pauses and resumes where it was).

## At camp
1. Start the Campapalooza playlist in Spotify (**shuffle off, repeat off**).
2. In the app, press **▶ Start the party**. A notification shows "Next clip in N songs", with **🎲 Clip now** and **Stop** buttons.
3. Lock the phone and enjoy.

## Test before you go (do this in airplane mode)
- [ ] Turn on airplane mode, start Spotify on the downloaded playlist, then start the party.
- [ ] Set *Min/Max songs* to 1 and skip a song in Spotify. A clip should play, then the song should restart from the beginning.
- [ ] Lock the screen for 20+ minutes with music playing. Clips should still fire. (If they don't, check the battery setting.)
- [ ] Press **🎲 Clip now** from the notification mid-song. Spotify should resume where it paused.
- [ ] Let a song finish: the reveal should name who picked it, then the next song starts from 0:00.
- [ ] Set the rules back to normal.

## Building it yourself (optional)
GitHub Actions builds and tests the APK on every push that touches `android/`, then publishes it to the `clips-latest` release. To build locally, open `android/` in Android Studio, or with an Android SDK installed run:
```bash
cd android && ./gradlew testDebugUnitTest assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk   # with USB debugging on
```
`app/debug.keystore` is committed on purpose. Every build is signed with the same key, so an update installs over the previous version. It's a throwaway debug key, so don't use it for a Play Store release.

## Code
| File | What |
|---|---|
| `PartyService.kt` | Foreground service: finds Spotify's media session, counts songs, pauses/plays, plays clips (MediaPlayer + LoudnessEnhancer) |
| `Model.kt` | Rules, clip picker (cooldowns, no repeats per round), song counter. Pure Kotlin, unit tested |
| `Store.kt` | Clip library + settings saved as JSON; live status shared with the UI |
| `MainActivity.kt` | Jetpack Compose UI: setup checklist, party controls, rules, categories, clips, log |
| `MediaListener.kt` | Empty `NotificationListenerService`. It exists so Android grants media session access |
