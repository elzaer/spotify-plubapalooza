package com.campapalooza.clips

import kotlinx.serialization.Serializable
import kotlin.random.Random

@Serializable
data class Clip(
    val id: String,
    val name: String,
    val file: String,          // file name inside filesDir/clips
    val category: String,
    val enabled: Boolean = true,
)

@Serializable
data class Category(
    val name: String,
    val cooldownMin: Int = 0,  // minimum minutes between two clips from this category
)

@Serializable
data class Rules(
    val startMinute: Int = 10 * 60, // clips allowed from 10:00…
    val endMinute: Int = 2 * 60,    // …until 02:00 (wraps past midnight). start == end means "always".
    val minSongs: Int = 5,          // a clip every minSongs..maxSongs songs
    val maxSongs: Int = 8,
    val boostDb: Int = 6,           // loudness boost for clips recorded quietly on a phone
    val revealEnabled: Boolean = true, // after every song: "That one was added by… Luke!"
)

@Serializable
data class Library(
    val clips: List<Clip> = emptyList(),
    val categories: List<Category> = DEFAULT_CATEGORIES,
    val rules: Rules = Rules(),
    val lastPlayedAt: Map<String, Long> = emptyMap(),        // category -> epoch ms
    val playedThisRound: Map<String, List<String>> = emptyMap(), // category -> clip ids played since the last reset
    val picks: List<Pick> = emptyList(),   // who picked each song, from the mixer's picks file
    val picksPlaylist: String = "",
)

/** One song from the mixer's campapalooza-picks.json. */
@Serializable
data class Pick(
    val title: String,
    val artists: List<String> = emptyList(),
    val uri: String = "",
    val pickedBy: List<String> = emptyList(),
)

@Serializable
data class PicksFile(
    val format: String = "",
    val playlist: String = "",
    val tracks: List<Pick> = emptyList(),
)

/** Clips in this category are pieces of the after-song reveal, never played on their own in rotation. */
const val REVEAL_CATEGORY = "Reveal"

object Reveal {
    private val TITLE_NOISE = listOf(
        Regex("""\s*[-–—]\s*(\d{4}\s*)?(remaster(ed)?|re-?master(ed)?|mono|stereo|single|radio|album|original|explicit|clean|live|acoustic|edit|version|mix|remix|deluxe|bonus)\b.*$""", RegexOption.IGNORE_CASE),
        Regex("""\s*[(\[](feat\.?|ft\.?|with|featuring)\s[^)\]]*[)\]]""", RegexOption.IGNORE_CASE),
        Regex("""\s*[(\[][^)\]]*(remaster(ed)?|version|edit|mono|stereo|explicit|deluxe|bonus)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE),
    )

    /** Same idea as the mixer's normaliseTitle/normaliseArtist, so phone and mixer agree on a song. */
    fun norm(s: String?, isTitle: Boolean = false): String {
        var t = s.orEmpty()
        if (isTitle) TITLE_NOISE.forEach { t = it.replace(t, "") }
        t = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "")
        t = t.lowercase().replace("&", "and")
        if (!isTitle) t = t.removePrefix("the ")
        return t.replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    /** Spotify reports "Artist A, Artist B"; the first artist is the stable one. */
    fun firstArtist(artist: String?): String = artist.orEmpty().split(", ").first()

    fun key(title: String?, artist: String?) = norm(title, isTitle = true) + "|" + norm(firstArtist(artist))

    class Index(picks: List<Pick>) {
        private val byKey = HashMap<String, List<String>>()
        private val byTitle = HashMap<String, MutableList<List<String>>>()

        init {
            for (p in picks) {
                byKey[key(p.title, p.artists.firstOrNull())] = p.pickedBy
                byTitle.getOrPut(norm(p.title, isTitle = true)) { mutableListOf() }.add(p.pickedBy)
            }
        }

        val size get() = byKey.size

        /** Who picked this song, or null if it isn't in the picks file. Falls back to a unique title. */
        fun lookup(title: String?, artist: String?): List<String>? =
            byKey[key(title, artist)] ?: byTitle[norm(title, isTitle = true)]?.singleOrNull()
    }

    private fun pieceName(c: Clip) = c.name.substringBefore(" (").trim() // "name-Luke (fake)" -> "name-Luke"

    private fun pieces(clips: List<Clip>) = clips.filter { it.enabled && it.category == REVEAL_CATEGORY }

    /** Mates with a recorded name piece (as written after "name-"). */
    fun namesAvailable(clips: List<Clip>): List<String> =
        pieces(clips).map(::pieceName).filter { it.startsWith("name-", true) }.map { it.substring(5) }

    fun introCount(clips: List<Clip>) = pieces(clips).count { pieceName(it).startsWith("intro", true) }

    private fun nameClip(pool: List<Clip>, mate: String): Clip? {
        val want = listOf(mate.trim(), mate.trim().substringBefore(' '))
        return pool.firstOrNull { c ->
            val n = pieceName(c)
            n.startsWith("name-", true) && want.any { n.substring(5).equals(it, true) }
        }
    }

    /**
     * The clips to play for a song picked by [pickers]: a random lead-in (not the same as last time)
     * then the name, or for a crowd favourite the crowd lead-in, the names and "and" before the last.
     * Null if there's nothing to say (no lead-in or no name recorded).
     */
    fun plan(pickers: List<String>, clips: List<Clip>, rnd: Random, lastIntroId: String? = null): List<Clip>? {
        val pool = pieces(clips)
        val names = pickers.mapNotNull { nameClip(pool, it) }.distinct()
        if (names.isEmpty()) return null
        val intros = pool.filter { pieceName(it).startsWith("intro", true) }
        val crowd = pool.firstOrNull { pieceName(it).equals("crowd", true) }
        val and = pool.firstOrNull { pieceName(it).equals("and", true) }
        val lead = if (names.size > 1 && crowd != null) crowd
            else intros.filter { it.id != lastIntroId }.ifEmpty { intros }.randomOrNull(rnd) ?: return null
        val seq = mutableListOf(lead)
        names.forEachIndexed { i, n ->
            if (i == names.lastIndex && i > 0 && and != null) seq += and
            seq += n
        }
        return seq
    }
}

val DEFAULT_CATEGORIES = listOf(
    Category("Beer Run", cooldownMin = 60),
    Category("Lions Quiz", cooldownMin = 30),
    Category("Chat Facts", cooldownMin = 0),
    Category("Grand Final", cooldownMin = 120), // only a handful of clips, so keep them special
    Category("Stings", cooldownMin = 0),
    Category("Shout-outs", cooldownMin = 30),
)

object ClipPicker {

    fun inWindow(minuteOfDay: Int, r: Rules): Boolean = when {
        r.startMinute == r.endMinute -> true
        r.startMinute < r.endMinute -> minuteOfDay >= r.startMinute && minuteOfDay < r.endMinute
        else -> minuteOfDay >= r.startMinute || minuteOfDay < r.endMinute
    }

    fun cooledDown(lib: Library, cat: Category, nowMs: Long): Boolean {
        val last = lib.lastPlayedAt[cat.name] ?: return true
        return nowMs - last >= cat.cooldownMin * 60_000L
    }

    private fun pool(lib: Library, category: String) =
        lib.clips.filter { it.enabled && it.category == category && it.category != REVEAL_CATEGORY }

    /** Categories that have clips and whose cooldown has passed. */
    fun eligibleCategories(lib: Library, nowMs: Long): List<Category> =
        lib.categories.filter { pool(lib, it.name).isNotEmpty() && cooledDown(lib, it, nowMs) }

    /** Automatic pick: random eligible category, then a clip that hasn't played this round. */
    fun pick(lib: Library, nowMs: Long, rnd: Random): Pair<Clip, Library>? {
        val cats = eligibleCategories(lib, nowMs)
        if (cats.isEmpty()) return null
        return pickInCategory(lib, cats.random(rnd).name, nowMs, rnd)
    }

    /**
     * Pick from one category (ignores cooldown; used for manual "play one now" too).
     * Every clip in a category plays once before any repeats, and a new round never starts with
     * the clip that just played.
     */
    fun pickInCategory(lib: Library, category: String, nowMs: Long, rnd: Random): Pair<Clip, Library>? {
        val pool = pool(lib, category)
        if (pool.isEmpty()) return null
        val played = lib.playedThisRound[category].orEmpty()
        var fresh = pool.filter { it.id !in played }
        var round = played
        if (fresh.isEmpty()) {
            val last = played.lastOrNull()
            fresh = pool.filter { it.id != last }.ifEmpty { pool }
            round = emptyList()
        }
        val clip = fresh.random(rnd)
        return clip to recordPlay(lib, clip, nowMs, round)
    }

    private fun recordPlay(lib: Library, clip: Clip, nowMs: Long, round: List<String>) = lib.copy(
        lastPlayedAt = lib.lastPlayedAt + (clip.category to nowMs),
        playedThisRound = lib.playedThisRound + (clip.category to (round + clip.id)),
    )

    /** For a clip chosen by hand in the list. */
    fun recordManual(lib: Library, clip: Clip, nowMs: Long): Library {
        val played = lib.playedThisRound[clip.category].orEmpty()
        return recordPlay(lib, clip, nowMs, if (clip.id in played) played - clip.id else played)
    }
}

/** Counts song changes and decides when the next clip is due. */
class SongCounter(private val rnd: Random = Random.Default) {
    var lastKey: String? = null
        private set
    var songsUntilClip: Int = 0
        private set

    fun reset(rules: Rules) {
        val lo = rules.minSongs.coerceAtLeast(1)
        val hi = rules.maxSongs.coerceAtLeast(lo)
        songsUntilClip = rnd.nextInt(lo, hi + 1)
    }

    /** Remember the current song without counting it (e.g. when we first connect). */
    fun baseline(key: String?) {
        lastKey = key
    }

    /** Returns true if this is a new song (and counts it). */
    fun onTrack(key: String): Boolean {
        if (key == lastKey) return false
        val first = lastKey == null
        lastKey = key
        if (!first) songsUntilClip--
        return !first
    }

    val due: Boolean get() = songsUntilClip <= 0
}
