package com.campapalooza.clips

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Clip library, rules and play history, saved as JSON in app storage. Shared by the UI and the service. */
object Store {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val _library = MutableStateFlow(Library())
    val library: StateFlow<Library> = _library.asStateFlow()
    private var appContext: Context? = null

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        val f = libraryFile()
        if (f.exists()) {
            runCatching { _library.value = json.decodeFromString(Library.serializer(), f.readText()) }
                .onFailure { Party.log("Couldn't read saved settings: ${it.message}") }
        }
    }

    fun clipsDir(): File = File(appContext!!.filesDir, "clips").apply { mkdirs() }
    fun clipFile(clip: Clip): File = File(clipsDir(), clip.file)
    private fun libraryFile() = File(appContext!!.filesDir, "library.json")

    @Synchronized
    fun update(transform: (Library) -> Library) {
        _library.update(transform)
        val f = libraryFile()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(json.encodeToString(Library.serializer(), _library.value))
        tmp.renameTo(f)
    }

    /** Copies picked audio files into app storage so they're always there offline. */
    fun importClips(context: Context, uris: List<Uri>): Int {
        var added = 0
        for (uri in uris) {
            runCatching {
                val display = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "clip"
                val ext = display.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..5 } ?: "m4a"
                val id = UUID.randomUUID().toString()
                val file = "$id.$ext"
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    File(clipsDir(), file).outputStream().use { input.copyTo(it) }
                }
                val base = display.substringBeforeLast('.').replace('_', ' ').trim().ifEmpty { "Clip" }
                // Files from clips/build.py are named "Category - id.m4a": file them straight into that
                // category, creating it if needed. Anything else is guessed from the name.
                val prefixed = base.split(" - ", limit = 2).takeIf { it.size == 2 && it[0].isNotBlank() }
                val name = prefixed?.get(1)?.trim() ?: base
                update { lib ->
                    val cats = lib.categories.map { it.name }
                    val category = prefixed?.get(0)?.trim()?.let { p -> cats.firstOrNull { it.equals(p, true) } ?: p }
                        ?: guessCategory(base, cats)
                    val newCats = if (cats.any { it.equals(category, true) }) lib.categories
                        else lib.categories + Category(category, cooldownFor(category))
                    lib.copy(categories = newCats, clips = lib.clips + Clip(id, name, file, category))
                }
                added++
            }.onFailure { Party.log("Import failed: ${it.message}") }
        }
        return added
    }

    /** Loads the mixer's campapalooza-picks.json (who picked each song) for the after-song reveal. */
    fun importPicks(context: Context, uri: Uri): Int {
        val text = context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        val file = json.decodeFromString(PicksFile.serializer(), text)
        require(file.tracks.isNotEmpty()) { "That file has no songs in it. Is it the picks file from the mixer?" }
        update { it.copy(picks = file.tracks, picksPlaylist = file.playlist) }
        return file.tracks.size
    }

    fun deleteClip(clip: Clip) {
        clipFile(clip).delete()
        update { lib -> lib.copy(clips = lib.clips.filterNot { it.id == clip.id }) }
    }

    private fun cooldownFor(category: String) =
        DEFAULT_CATEGORIES.firstOrNull { it.name.equals(category, true) }?.cooldownMin ?: 0

    private fun guessCategory(name: String, cats: List<String>): String {
        val n = name.lowercase()
        cats.firstOrNull { n.contains(it.lowercase()) }?.let { return it }
        if ("beer" in n || "drink" in n) cats.firstOrNull { "beer" in it.lowercase() }?.let { return it }
        return cats.firstOrNull { it.equals("Stings", true) } ?: cats.firstOrNull() ?: "Stings"
    }
}

data class PartyStatus(
    val running: Boolean = false,
    val spotifyConnected: Boolean = false,
    val spotifyPlaying: Boolean = false,
    val nowPlaying: String? = null,
    val songsUntilClip: Int? = null,
    val inWindow: Boolean = false,
    val playingClip: String? = null,
    val log: List<String> = emptyList(),
)

/** Live status shared between the service and the screen (same process). */
object Party {
    private val _status = MutableStateFlow(PartyStatus())
    val status: StateFlow<PartyStatus> = _status.asStateFlow()
    private val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    fun set(transform: (PartyStatus) -> PartyStatus) = _status.update(transform)

    fun log(msg: String) = _status.update {
        it.copy(log = (listOf("${fmt.format(Date())}  $msg") + it.log).take(40))
    }
}
