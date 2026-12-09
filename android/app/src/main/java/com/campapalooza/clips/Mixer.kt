package com.campapalooza.clips

import kotlin.random.Random

/**
 * The mixer, ported from mixer/js/mixer.js so the phone and the web mixer give the same results.
 * Pure logic: no Android, no network, unit tested.
 */

data class Artist(val id: String?, val name: String)

data class Track(
    val id: String?,
    val uri: String,
    val name: String,
    val artists: List<Artist>,
    val isrc: String? = null,
    val durationMs: Long = 0,
    val pickedBy: List<String> = emptyList(),
)

data class Source(val mate: String, val tracks: List<Track>)

data class Merged(val tracks: List<Track>, val duplicatesRemoved: Int, val inputCount: Int)

data class Analysis(val artistClashes: Int, val longestMateRun: Int, val durationMs: Long)

object Mixer {
    const val CROWD_FAVOURITES = "★ Crowd favourites"

    fun normaliseTitle(title: String?) = Reveal.norm(title, isTitle = true)
    fun normaliseArtist(name: String?) = Reveal.norm(name, isTitle = false)

    fun identityKeys(t: Track): List<String> {
        val keys = mutableListOf<String>()
        if (!t.id.isNullOrBlank()) keys += "id:${t.id}"
        if (!t.isrc.isNullOrBlank()) keys += "isrc:${t.isrc.uppercase()}"
        val artist = normaliseArtist(t.artists.firstOrNull()?.name)
        val title = normaliseTitle(t.name)
        if (artist.isNotEmpty() && title.isNotEmpty()) keys += "nt:$artist|$title"
        return keys
    }

    /** Merge the mates' lists; the same song (by id, ISRC or artist + title) becomes one track picked by several mates. */
    fun mergeAndDedupe(sources: List<Source>): Merged {
        val out = mutableListOf<MutableTrack>()
        val byKey = HashMap<String, MutableTrack>()
        var input = 0
        for ((mate, tracks) in sources) {
            for (t in tracks) {
                input++
                val keys = identityKeys(t)
                val existing = keys.firstNotNullOfOrNull { byKey[it] }
                if (existing != null) {
                    if (mate !in existing.pickedBy) existing.pickedBy += mate
                    keys.forEach { byKey.putIfAbsent(it, existing) }
                    continue
                }
                val merged = MutableTrack(t, mutableListOf(mate))
                out += merged
                keys.forEach { byKey[it] = merged }
            }
        }
        val tracks = out.map { it.track.copy(pickedBy = it.pickedBy.toList()) }
        return Merged(tracks, input - tracks.size, input)
    }

    private class MutableTrack(val track: Track, val pickedBy: MutableList<String>)

    private fun artistKeys(t: Track): List<String> =
        t.artists.map { a -> a.id?.takeIf { it.isNotBlank() } ?: normaliseArtist(a.name) }.filter { it.isNotEmpty() }

    private fun group(t: Track, spreadMates: Boolean) = when {
        !spreadMates -> "all"
        t.pickedBy.size > 1 -> CROWD_FAVOURITES
        else -> t.pickedBy.firstOrNull() ?: "?"
    }

    private class Group(val name: String, val queue: MutableList<Track>, val size: Int, val tiebreak: Int) {
        var placed = 0
    }

    /**
     * Each mate's picks (and the crowd favourites as their own group) spread evenly through the
     * playlist; no artist within [artistGap] songs of itself, relaxed only when impossible.
     */
    fun smartShuffle(tracks: List<Track>, artistGap: Int = 10, spreadMates: Boolean = true, rnd: Random = Random.Default): List<Track> {
        val groups = tracks.groupBy { group(it, spreadMates) }.map { (name, list) ->
            Group(name, list.shuffled(rnd).toMutableList(), list.size, rnd.nextInt(1_000_000_000))
        }
        val total = tracks.size
        val remaining = HashMap<String, Int>()
        tracks.forEach { t -> artistKeys(t).forEach { remaining[it] = (remaining[it] ?: 0) + 1 } }

        val order = ArrayList<Track>(total)
        val recent = ArrayDeque<List<String>>()

        fun blocked(t: Track, gap: Int): Boolean {
            if (gap <= 0) return false
            val keys = artistKeys(t)
            return recent.toList().takeLast(gap).any { ks -> ks.any { it in keys } }
        }

        while (order.size < total) {
            val candidates = groups.filter { it.queue.isNotEmpty() }.sortedWith(
                compareBy<Group> { ((it.placed + 0.5) / it.size) * total }.thenBy { it.tiebreak }
            )
            val slotsLeft = total - order.size
            fun pressure(t: Track) =
                (artistKeys(t).maxOfOrNull { remaining[it] ?: 0 } ?: 0).coerceAtLeast(0) * (artistGap + 1).toDouble() / slotsLeft

            var picked: Pair<Group, Int>? = null
            var gap = artistGap
            while (gap >= 0 && picked == null) {
                for (g in candidates) {
                    var idx = -1
                    var best = -1.0
                    for (i in g.queue.indices) {
                        val t = g.queue[i]
                        if (blocked(t, gap)) continue
                        if (idx == -1) { idx = i; best = pressure(t); continue }
                        val p = pressure(t)
                        // The queue is already shuffled, so the first free track is a random pick; only
                        // override it for an artist at risk of running out of room to stay spaced.
                        if (p > 0.6 && p > best) { idx = i; best = p }
                    }
                    if (idx != -1) { picked = g to idx; break }
                }
                gap--
            }
            val (g, idx) = picked!!
            val track = g.queue.removeAt(idx)
            g.placed++
            artistKeys(track).forEach { remaining[it] = (remaining[it] ?: 1) - 1 }
            order += track
            recent.addLast(artistKeys(track))
            if (recent.size > artistGap) recent.removeFirst()
        }
        return order
    }

    fun analyse(order: List<Track>, artistGap: Int = 10): Analysis {
        var clashes = 0
        for (i in order.indices) {
            val keys = artistKeys(order[i])
            for (j in maxOf(0, i - artistGap) until i) {
                if (artistKeys(order[j]).any { it in keys }) { clashes++; break }
            }
        }
        var longest = 0
        var run = 0
        var prev: String? = null
        for (t in order) {
            val m = if (t.pickedBy.size > 1) CROWD_FAVOURITES else t.pickedBy.firstOrNull()
            run = if (m == prev) run + 1 else 1
            prev = m
            longest = maxOf(longest, run)
        }
        return Analysis(clashes, longest, order.sumOf { it.durationMs })
    }

    /** The reveal's picks list for a finished mix. */
    fun picks(order: List<Track>) = order.map { t ->
        Pick(title = t.name, artists = t.artists.map { it.name }, uri = t.uri, pickedBy = t.pickedBy)
    }
}
