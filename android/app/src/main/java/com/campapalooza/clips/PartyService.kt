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
        if (!counter.onTrack(trackKey(m))) return
        Party.set { it.copy(nowPlaying = trackLabel(m)) }
        if (player != null) { refresh(); return } // a clip is already playing (someone skipped)

        val lib = Store.library.value
        if (!inWindow(lib.rules)) { refresh(); return }
        if (!counter.due) { refresh(); return }
        if (!spotifyPlaying()) { refresh(); return } // wait for a song that's actually playing

        val pick = ClipPicker.pick(lib, System.currentTimeMillis(), rnd)
        if (pick == null) {
            Party.log("Clip due but every category is cooling down. Trying again next song.")
            refresh()
            return
        }
        Store.update { pick.second }
        counter.reset(lib.rules)
        playClip(pick.first, rewind = true)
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
            else -> ClipPicker.pick(lib, now, rnd) ?: lib.clips.filter { it.enabled }.randomOrNull(rnd)
                ?.let { it to ClipPicker.recordManual(lib, it, now) }
        }
        if (pick == null) {
            Party.log("No clips to play yet. Add some first.")
            return
        }
        Store.update { pick.second }
        playClip(pick.first, rewind = false)
    }

    private fun playClip(clip: Clip, rewind: Boolean) {
        finishClip(resume = false)
        val file = Store.clipFile(clip)
        if (!file.exists()) {
            Party.log("Clip file missing: ${clip.name}")
            return
        }
        val wasPlaying = spotifyPlaying()
        resumeSpotify = wasPlaying
        rewindOnResume = rewind
        if (wasPlaying) controller?.transportControls?.pause()
        Party.set { it.copy(playingClip = clip.name) }
        Party.log("🔊 ${clip.category}: ${clip.name}")

        // Give Spotify a moment to fade out before the clip starts.
        clipHandler.postDelayed({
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
                mp.setOnCompletionListener { finishClip(resume = true) }
                mp.setOnErrorListener { _, what, extra ->
                    Party.log("Couldn't play ${clip.name} ($what/$extra)")
                    finishClip(resume = true)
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
                finishClip(resume = true)
            }
            refresh()
        }, 300)
    }

    private fun finishClip(resume: Boolean) {
        clipHandler.removeCallbacksAndMessages(null)
        enhancer?.release(); enhancer = null
        player?.let { runCatching { it.stop() }; it.release() }
        val hadClip = player != null
        player = null
        Party.set { it.copy(playingClip = null) }
        if (resume && resumeSpotify) {
            controller?.transportControls?.let { tc ->
                if (rewindOnResume) tc.seekTo(0) // the new song only played ~0.3s before we paused it
                tc.play()
            }
        }
        resumeSpotify = false
        if (hadClip) refresh()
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
