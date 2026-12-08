package com.campapalooza.clips

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.Calendar
import kotlin.random.Random

/**
 * The party: watches Spotify's media session (works offline), counts songs, and between songs
 * pauses Spotify, plays a clip, then restarts the new song from 0:00.
 */
class PartyService : Service() {

    companion object {
        const val SPOTIFY = "com.spotify.music"
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val ACTION_PLAY = "play"
        private const val ACTION_TEST_REVEAL = "test_reveal"
        private const val EXTRA_CLIP = "clip"
        private const val EXTRA_CATEGORY = "category"
        private const val CHANNEL = "party"
        private const val NOTIF_ID = 1

        fun start(ctx: Context) = send(ctx, Intent(ctx, PartyService::class.java).setAction(ACTION_START))
        fun stop(ctx: Context) = ctx.startService(Intent(ctx, PartyService::class.java).setAction(ACTION_STOP))

        /** Play a specific clip, or a random one from [category], or a random eligible one if both are null. */
        fun playNow(ctx: Context, clipId: String? = null, category: String? = null) = send(
            ctx, Intent(ctx, PartyService::class.java).setAction(ACTION_PLAY)
                .putExtra(EXTRA_CLIP, clipId).putExtra(EXTRA_CATEGORY, category)
        )

        fun testReveal(ctx: Context) = send(ctx, Intent(ctx, PartyService::class.java).setAction(ACTION_TEST_REVEAL))

        private fun send(ctx: Context, i: Intent) = ContextCompat.startForegroundService(ctx, i)
    }

    private val handler = Handler(Looper.getMainLooper())      // media session callbacks
    private val clipHandler = Handler(Looper.getMainLooper())  // delayed clip start only
    private val rnd = Random.Default
    private val counter = SongCounter(rnd)
    private lateinit var msm: MediaSessionManager
    private val listenerComponent by lazy { ComponentName(this, MediaListener::class.java) }

    private var controller: MediaController? = null
    private var player: MediaPlayer? = null
    private var enhancer: LoudnessEnhancer? = null
    private var resumeSpotify = false
    private var rewindOnResume = false
    private var listening = false
    private var prevMeta: MediaMetadata? = null       // the song before the current one, for the reveal
    private var lastIntroId: String? = null
    private var revealIndex: Reveal.Index? = null
    private var revealIndexOf: List<Pick>? = null
    private var queue: ArrayDeque<Clip> = ArrayDeque()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        msm = getSystemService(MediaSessionManager::class.java)
        counter.reset(Store.library.value.rules)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        when (intent?.action) {
            ACTION_STOP -> {
                Party.log("Party stopped")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TEST_REVEAL -> {
                attach()
                testReveal()
            }
            ACTION_PLAY -> {
                attach()
                manualPlay(intent.getStringExtra(EXTRA_CLIP), intent.getStringExtra(EXTRA_CATEGORY))
            }
            else -> {
                attach()
                Party.log("Party started 🎉")
            }
        }
        refresh()
        return START_STICKY
    }

    override fun onDestroy() {
        finishClip(resume = false)
        controller?.unregisterCallback(callback)
        controller = null
        if (listening) runCatching { msm.removeOnActiveSessionsChangedListener(sessionsListener) }
        listening = false
        Party.set { it.copy(running = false, spotifyConnected = false, spotifyPlaying = false, songsUntilClip = null) }
        super.onDestroy()
    }

    // ---------- Spotify session ----------

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> bind(list.orEmpty()) }

    private fun attach() {
        if (listening) return
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, handler)
            listening = true
            bind(msm.getActiveSessions(listenerComponent))
        } catch (e: SecurityException) {
            Party.log("⚠️ Notification access is off, so the app can't see Spotify. Turn it on in Setup.")
        }
    }

    private fun bind(sessions: List<MediaController>) {
        val c = sessions.firstOrNull { it.packageName == SPOTIFY }
        if (c?.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(callback)
        controller = c
        if (c != null) {
            c.registerCallback(callback, handler)
            counter.baseline(c.metadata?.let(::trackKey))
            prevMeta = c.metadata
            Party.set { it.copy(nowPlaying = c.metadata?.let(::trackLabel)) }
            Party.log("Connected to Spotify")
        } else {
            Party.log("Waiting for Spotify… open it and press play")
        }
        refresh()
    }

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            metadata?.let(::onTrack)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) = refresh()

        override fun onSessionDestroyed() {
            controller = null
            Party.log("Spotify closed")
            refresh()
        }
    }

    private fun trackKey(m: MediaMetadata): String =
        m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
            ?: "${m.getString(MediaMetadata.METADATA_KEY_TITLE)}|${m.getString(MediaMetadata.METADATA_KEY_ARTIST)}"

    private fun trackLabel(m: MediaMetadata): String =
        listOfNotNull(m.getString(MediaMetadata.METADATA_KEY_TITLE), m.getString(MediaMetadata.METADATA_KEY_ARTIST))
            .joinToString(" · ")

    private fun spotifyPlaying(): Boolean = when (controller?.playbackState?.state) {
        PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING -> true
        else -> false
    }

    private fun onTrack(m: MediaMetadata) {
        val finished = prevMeta           // the song that just ended
        val key = trackKey(m)
        if (key != counter.lastKey) prevMeta = m
        if (!counter.onTrack(key)) return
        Party.set { it.copy(nowPlaying = trackLabel(m)) }
        if (busy()) { refresh(); return } // something's already playing (someone skipped)
        if (!spotifyPlaying()) { refresh(); return }

        val lib = Store.library.value
        val toPlay = mutableListOf<Clip>()

        // 1. Who picked the song that just finished? (all day)
        if (lib.rules.revealEnabled && finished != null) revealFor(finished, lib)?.let { toPlay += it }

        // 2. A clip, if one is due and we're in clip hours.
        if (inWindow(lib.rules) && counter.due) {
            val pick = ClipPicker.pick(lib, System.currentTimeMillis(), rnd)
            if (pick == null) {
                Party.log("Clip due but every category is cooling down. Trying again next song.")
            } else {
                Store.update { pick.second }
                counter.reset(lib.rules)
                toPlay += pick.first
            }
        }

        if (toPlay.isEmpty()) refresh() else playSequence(toPlay, rewind = true)
    }

    private fun picksIndex(lib: Library): Reveal.Index {
        if (revealIndexOf !== lib.picks) {
            revealIndex = Reveal.Index(lib.picks)
            revealIndexOf = lib.picks
        }
        return revealIndex!!
    }

    /** The reveal pieces for a finished song, or null (unknown song, or nothing recorded). */
    private fun revealFor(song: MediaMetadata, lib: Library): List<Clip>? {
        if (lib.picks.isEmpty()) return null
        val title = song.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist = song.getString(MediaMetadata.METADATA_KEY_ARTIST)
        val pickers = picksIndex(lib).lookup(title, artist)
        if (pickers == null) {
            Party.log("🎤 Not in the picks file: $title")
            return null
        }
        val plan = Reveal.plan(pickers, lib.clips, rnd, lastIntroId)
        if (plan == null) {
            Party.log("🎤 No reveal recorded for ${pickers.joinToString(" & ")}")
            return null
        }
        lastIntroId = plan.first().id
        Party.log("🎤 $title: ${pickers.joinToString(" & ")}")
        return plan
    }

    /** Test button: reveal a random song from the picks file, without pausing for a song change. */
    private fun testReveal() {
        val lib = Store.library.value
        val pick = lib.picks.randomOrNull(rnd) ?: run { Party.log("Load a picks file first."); return }
        val plan = Reveal.plan(pick.pickedBy, lib.clips, rnd, lastIntroId)
            ?: run { Party.log("Add the Reveal audio files first."); return }
        lastIntroId = plan.first().id
        Party.log("🎤 Test: ${pick.title} → ${pick.pickedBy.joinToString(" & ")}")
        playSequence(plan, rewind = false)
    }

    private fun inWindow(r: Rules): Boolean {
        val cal = Calendar.getInstance()
        return ClipPicker.inWindow(cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE), r)
    }

    // ---------- Clip playback ----------

    private fun manualPlay(clipId: String?, category: String?) {
        val lib = Store.library.value
        val now = System.currentTimeMillis()
        val pick: Pair<Clip, Library>? = when {
            clipId != null -> lib.clips.firstOrNull { it.id == clipId }?.let { it to ClipPicker.recordManual(lib, it, now) }
            category != null -> ClipPicker.pickInCategory(lib, category, now, rnd)
            else -> ClipPicker.pick(lib, now, rnd) ?: lib.clips.filter { it.enabled && it.category != REVEAL_CATEGORY }.randomOrNull(rnd)
                ?.let { it to ClipPicker.recordManual(lib, it, now) }
        }
        if (pick == null) {
            Party.log("No clips to play yet. Add some first.")
            return
        }
        Store.update { pick.second }
        playSequence(listOf(pick.first), rewind = false)
    }

    /**
     * Pause Spotify, play [clips] one after another, then resume Spotify. With [rewind], the song that
     * had just started goes back to 0:00 (it only played a fraction of a second before we paused it).
     */
    private fun playSequence(clips: List<Clip>, rewind: Boolean) {
        finishClip(resume = false)
        queue = ArrayDeque(clips)
        val wasPlaying = spotifyPlaying()
        resumeSpotify = wasPlaying
        rewindOnResume = rewind
        if (wasPlaying) controller?.transportControls?.pause()
        // Give Spotify a moment to fade out before the first piece starts.
        clipHandler.postDelayed({ playNext() }, 300)
    }

    private fun playNext() {
        val clip = queue.removeFirstOrNull()
        if (clip == null) { finishClip(resume = true); return }
        releasePlayer()
        val file = Store.clipFile(clip)
        if (!file.exists()) {
            Party.log("Clip file missing: ${clip.name}")
            playNext()
            return
        }
        Party.set { it.copy(playingClip = if (clip.category == REVEAL_CATEGORY) "Who picked it?" else clip.name) }
        if (clip.category != REVEAL_CATEGORY) Party.log("🔊 ${clip.category}: ${clip.name}")
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA) // same volume and speaker as Spotify
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener {
                // A short beat between pieces: suspense before a name, a breath before a clip.
                val next = queue.firstOrNull()
                val gap = when {
                    next == null -> 0L
                    next.category == REVEAL_CATEGORY && clip.category == REVEAL_CATEGORY -> 350L
                    else -> 700L
                }
                clipHandler.postDelayed({ playNext() }, gap)
            }
            mp.setOnErrorListener { _, what, extra ->
                Party.log("Couldn't play ${clip.name} ($what/$extra)")
                clipHandler.post { playNext() }
                true
            }
            mp.prepare()
            val boost = Store.library.value.rules.boostDb
            if (boost > 0) {
                enhancer = runCatching {
                    LoudnessEnhancer(mp.audioSessionId).apply {
                        setTargetGain(boost * 100) // millibels
                        enabled = true
                    }
                }.getOrNull()
            }
            mp.start()
        } catch (e: Exception) {
            Party.log("Couldn't play ${clip.name}: ${e.message}")
            clipHandler.post { playNext() }
        }
        refresh()
    }

    private fun busy() = player != null || queue.isNotEmpty()

    private fun releasePlayer() {
        enhancer?.release(); enhancer = null
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
    }

    private fun finishClip(resume: Boolean) {
        clipHandler.removeCallbacksAndMessages(null)
        val hadClip = player != null || queue.isNotEmpty()
        queue.clear()
        releasePlayer()
        Party.set { it.copy(playingClip = null) }
        if (resume && resumeSpotify) {
            controller?.transportControls?.let { tc ->
                if (rewindOnResume) tc.seekTo(0)
                tc.play()
            }
        }
        resumeSpotify = false
        if (hadClip || resume) refresh()
    }

    // ---------- Status + notification ----------

    private fun refresh() {
        val lib = Store.library.value
        Party.set {
            it.copy(
                running = true,
                spotifyConnected = controller != null,
                spotifyPlaying = spotifyPlaying(),
                songsUntilClip = counter.songsUntilClip.coerceAtLeast(0),
                inWindow = inWindow(lib.rules),
            )
        }
        getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification())
    }

    private fun statusLine(): String {
        val s = Party.status.value
        return when {
            s.playingClip != null -> "🔊 Playing: ${s.playingClip}"
            !s.spotifyConnected -> "Waiting for Spotify…"
            !s.inWindow -> "Outside clip hours. Music only."
            else -> "Next clip in ${s.songsUntilClip ?: "?"} song(s)"
        }
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Party mode", NotificationManager.IMPORTANCE_LOW))
        }
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        )
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, PartyService::class.java).setAction(ACTION_STOP), flags)
        val play = PendingIntent.getForegroundService(this, 2, Intent(this, PartyService::class.java).setAction(ACTION_PLAY), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_clip)
            .setContentTitle("🏕️ Campapalooza clips on")
            .setContentText(statusLine())
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "🎲 Clip now", play)
            .addAction(0, "Stop", stop)
            .build()
    }
}
