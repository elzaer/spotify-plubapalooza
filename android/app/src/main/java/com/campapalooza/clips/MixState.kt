package com.campapalooza.clips

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Calendar

data class MixUi(
    val signedInAs: String? = null,
    val myId: String? = null,
    val busy: String? = null,          // what's happening right now, or null
    val error: String? = null,
    val playlists: List<PlaylistInfo> = emptyList(),
    val selected: Map<String, String> = emptyMap(),  // playlist id -> mate name (in tick order)
    val artistGap: Int = 10,
    val spreadMates: Boolean = true,
    val merged: Merged? = null,
    val skipped: Int = 0,
    val order: List<Track> = emptyList(),
    val playlistName: String = "Campapalooza ${Calendar.getInstance().get(Calendar.YEAR)}",
    val created: CreatedPlaylist? = null,
)

/** The Mix tab's state and actions. Survives screen rotation; network work runs off the main thread. */
object MixState {
    private val _ui = MutableStateFlow(MixUi())
    val ui: StateFlow<MixUi> = _ui.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val trackCache = HashMap<String, Pair<List<Track>, Int>>()

    private fun set(t: (MixUi) -> MixUi) = _ui.update(t)

    private fun run(label: String, block: suspend () -> Unit) {
        set { it.copy(busy = label, error = null) }
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                var msg = e.message ?: e.toString()
                if (e is SpotifyException && e.status == 403) {
                    msg += "\n\nIn Development Mode Spotify only lets you read playlists you own or collaborate on. " +
                        "Ask the owner to add you as a collaborator, or copy the songs into a playlist of your own."
                }
                if (e is java.net.UnknownHostException) msg = "No internet connection. Mixing needs signal; playing at camp doesn't."
                set { it.copy(error = msg) }
            } finally {
                set { it.copy(busy = null) }
            }
        }
    }

    // ---------- Sign-in ----------

    fun signIn(context: Context) {
        if (Spotify.clientId.isBlank()) {
            set { it.copy(error = "Paste your Spotify app's Client ID first.") }
            return
        }
        context.startActivity(Intent(Intent.ACTION_VIEW, Spotify.authorizeUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun handleRedirect(uri: Uri) = run("Signing in…") {
        Spotify.handleRedirect(uri)
        loadMe()
        loadPlaylists()
    }

    /** On opening the tab: pick up an existing sign-in. */
    fun start() {
        if (Spotify.signedIn && _ui.value.signedInAs == null && _ui.value.busy == null) {
            run("Loading your playlists…") { loadMe(); loadPlaylists() }
        }
    }

    fun signOut() {
        Spotify.signOut()
        trackCache.clear()
        _ui.value = MixUi()
    }

    private suspend fun loadMe() {
        val (id, name) = Spotify.me()
        set { it.copy(signedInAs = name, myId = id) }
    }

    private suspend fun loadPlaylists() {
        val lists = Spotify.myPlaylists()
        set { it.copy(playlists = lists) }
    }

    fun refreshPlaylists() = run("Loading your playlists…") { loadPlaylists() }

    // ---------- Picking playlists ----------

    private fun defaultMate(p: PlaylistInfo?): String {
        if (p == null || p.ownerId == _ui.value.myId) return ""
        // Use a reveal name if the owner's name starts with one ("Luke Rogers" -> "Luke").
        val names = Reveal.namesAvailable(Store.library.value.clips)
        return names.firstOrNull { p.owner.startsWith(it, ignoreCase = true) } ?: p.owner
    }

    fun toggle(id: String) = set { u ->
        val sel = if (id in u.selected) u.selected - id
            else u.selected + (id to defaultMate(u.playlists.firstOrNull { it.id == id }))
        u.copy(selected = sel, merged = null, order = emptyList(), created = null)
    }

    fun setMate(id: String, mate: String) = set { u ->
        u.copy(selected = u.selected + (id to mate), merged = null, order = emptyList(), created = null)
    }

    fun addByLink(text: String) {
        val id = Spotify.parsePlaylistId(text)
        if (id == null) { set { it.copy(error = "That doesn't look like a Spotify playlist link.") }; return }
        run("Finding that playlist…") {
            val p = _ui.value.playlists.firstOrNull { it.id == id } ?: Spotify.playlist(id)
            set { u ->
                u.copy(
                    playlists = if (u.playlists.any { it.id == id }) u.playlists else listOf(p) + u.playlists,
                    selected = u.selected + (id to (u.selected[id] ?: defaultMate(p))),
                )
            }
        }
    }

    fun setArtistGap(gap: Int) { set { it.copy(artistGap = gap.coerceIn(0, 50)) }; if (_ui.value.merged != null) reroll() }
    fun setSpread(on: Boolean) { set { it.copy(spreadMates = on) }; if (_ui.value.merged != null) reroll() }
    fun setPlaylistName(name: String) = set { it.copy(playlistName = name) }

    // ---------- Mixing ----------

    fun mix() = run("Loading songs…") {
        val u = _ui.value
        val sources = mutableListOf<Source>()
        var skipped = 0
        for ((id, mate) in u.selected) {
            val name = u.playlists.firstOrNull { it.id == id }?.name ?: id
            set { it.copy(busy = "Loading \"$name\"…") }
            val (tracks, s) = trackCache.getOrPut(id) { Spotify.playlistTracks(id) }
            skipped += s
            sources += Source(mate.trim(), tracks)
        }
        val merged = Mixer.mergeAndDedupe(sources)
        set { it.copy(merged = merged, skipped = skipped, created = null) }
        reroll()
    }

    fun reroll() = set { u ->
        val m = u.merged ?: return@set u
        u.copy(order = Mixer.smartShuffle(m.tracks, u.artistGap, u.spreadMates), created = null)
    }

    /** Creates the playlist in Spotify, in this order, and loads the picks for the reveal. */
    fun create() = run("Creating playlist…") {
        val u = _ui.value
        val name = u.playlistName.trim().ifEmpty { "Campapalooza" }
        val mates = u.order.flatMap { it.pickedBy }.distinct().joinToString(", ")
        val pl = Spotify.createPlaylist(name, "Mixed by Campapalooza Clips. Picks from $mates. Play with shuffle OFF.")
        Spotify.addTracks(pl.id, u.order.map { it.uri }) { n, total -> set { it.copy(busy = "Adding songs… $n/$total") } }
        usePicks(name)
        set { it.copy(created = pl) }
        Party.log("Created \"$name\" (${u.order.size} songs) and loaded its picks for the reveal")
    }

    /** Loads this mix's "who picked what" into the reveal without creating a playlist. */
    fun usePicks(name: String = _ui.value.playlistName) {
        val order = _ui.value.order
        if (order.isEmpty()) return
        Store.update { it.copy(picks = Mixer.picks(order), picksPlaylist = name) }
    }

    fun openInSpotify(context: Context) {
        val pl = _ui.value.created ?: return
        val app = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:playlist:${pl.id}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(app) }
            .onFailure { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pl.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun clearError() = set { it.copy(error = null) }
}
