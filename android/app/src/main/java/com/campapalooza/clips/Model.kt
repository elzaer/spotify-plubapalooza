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
)

@Serializable
data class Library(
    val clips: List<Clip> = emptyList(),
    val categories: List<Category> = DEFAULT_CATEGORIES,
    val rules: Rules = Rules(),
    val lastPlayedAt: Map<String, Long> = emptyMap(),        // category -> epoch ms
    val playedThisRound: Map<String, List<String>> = emptyMap(), // category -> clip ids played since the last reset
)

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
        lib.clips.filter { it.enabled && it.category == category }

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
