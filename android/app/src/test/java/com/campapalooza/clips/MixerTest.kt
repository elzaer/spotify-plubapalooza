package com.campapalooza.clips

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Mirrors mixer/test/mixer.test.js so the app and the web mixer behave the same. */
class MixerTest {

    private fun track(id: String, name: String, artist: String, isrc: String? = null) =
        Track(id, "spotify:track:$id", name, listOf(Artist("a_$artist", artist)), isrc, 200_000)

    @Test fun normaliseTitleStripsVersionNoise() {
        assertEquals("wonderwall", Mixer.normaliseTitle("Wonderwall - Remastered 2014"))
        assertEquals("don t stop me now", Mixer.normaliseTitle("Don't Stop Me Now (feat. Someone)"))
        assertEquals("song", Mixer.normaliseTitle("Song (2011 Remaster)"))
        assertEquals("live forever", Mixer.normaliseTitle("Live Forever - Live"))
    }

    @Test fun dedupeByIdIsrcAndArtistTitle() {
        val m = Mixer.mergeAndDedupe(listOf(
            Source("Ann", listOf(track("1", "Song A", "X"), track("2", "Song B", "Y", isrc = "AU123"))),
            Source("Ben", listOf(
                track("1", "Song A", "X"),
                track("9", "Song B (Deluxe)", "Y2", isrc = "au123"),
                track("8", "Song A - 2011 Remaster", "X"),
                track("3", "Song C", "Z"),
            )),
        ))
        assertEquals(3, m.tracks.size)
        assertEquals(3, m.duplicatesRemoved)
        assertEquals(listOf("Ann", "Ben"), m.tracks.first { it.id == "1" }.pickedBy)
        assertEquals(listOf("Ann", "Ben"), m.tracks.first { it.id == "2" }.pickedBy)
        assertEquals(listOf("Ben"), m.tracks.first { it.id == "3" }.pickedBy)
    }

    private fun camp(seed: Int): List<Source> {
        val rnd = Random(seed)
        val shared = (0 until 40).map { track("s$it", "Shared $it", "Artist${it % 30}") }
        var next = 0
        return listOf("Ann", "Ben", "Cal", "Dee").map { mate ->
            val tracks = mutableListOf<Track>()
            val picks = mutableSetOf<Int>()
            while (picks.size < 12) picks += rnd.nextInt(shared.size)
            picks.forEach { tracks += shared[it] }
            while (tracks.size < 100) {
                val artist = if (rnd.nextDouble() < 0.3) "Artist${rnd.nextInt(10)}" else "Artist${rnd.nextInt(120)}"
                tracks += track("t${next++}", "Track $next", artist)
            }
            Source(mate, tracks)
        }
    }

    @Test fun everySongExactlyOnce() {
        val merged = Mixer.mergeAndDedupe(camp(1))
        val order = Mixer.smartShuffle(merged.tracks, rnd = Random(1))
        assertEquals(merged.tracks.size, order.size)
        assertEquals(merged.tracks.size, order.map { it.id }.toSet().size)
    }

    @Test fun artistGapAndMateSpreadHoldAcrossManySeeds() {
        for (seed in 1..60) {
            val merged = Mixer.mergeAndDedupe(camp(seed))
            val order = Mixer.smartShuffle(merged.tracks, artistGap = 10, rnd = Random(seed))
            val a = Mixer.analyse(order, 10)
            assertTrue("seed $seed: ${a.artistClashes} clashes", a.artistClashes <= 1)
            assertTrue("seed $seed: run of ${a.longestMateRun}", a.longestMateRun <= 2)
            for (m in listOf("Ann", "Ben", "Cal", "Dee", Mixer.CROWD_FAVOURITES)) {
                val pos = order.withIndex().filter { (_, t) ->
                    (if (t.pickedBy.size > 1) Mixer.CROWD_FAVOURITES else t.pickedBy[0]) == m
                }.map { it.index }
                val mean = pos.average() / order.size
                assertTrue("seed $seed: $m bunched ($mean)", kotlin.math.abs(mean - 0.5) < 0.1)
            }
        }
    }

    @Test fun reRollsDiffer() {
        val tracks = Mixer.mergeAndDedupe(camp(3)).tracks
        assertNotEquals(Mixer.smartShuffle(tracks).map { it.id }, Mixer.smartShuffle(tracks).map { it.id })
    }

    @Test fun impossibleGapRelaxesInsteadOfFailing() {
        val tracks = (0 until 20).map { track("x$it", "S$it", "OnlyArtist").copy(pickedBy = listOf("Ann")) }
        assertEquals(20, Mixer.smartShuffle(tracks, artistGap = 10).size)
    }

    @Test fun picksFeedTheReveal() {
        val merged = Mixer.mergeAndDedupe(listOf(
            Source("Elz", listOf(track("1", "Her Majesty - Remastered 2009", "The Beatles"))),
            Source("Matt", listOf(track("1", "Her Majesty - Remastered 2009", "The Beatles"))),
        ))
        val idx = Reveal.Index(Mixer.picks(merged.tracks))
        assertEquals(listOf("Elz", "Matt"), idx.lookup("Her Majesty - Remastered 2009", "The Beatles"))
    }
}
