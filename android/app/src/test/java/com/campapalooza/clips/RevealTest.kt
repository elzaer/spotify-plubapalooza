package com.campapalooza.clips

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class RevealTest {

    private val picks = listOf(
        Pick("Wonderwall - Remastered 2014", listOf("Oasis"), pickedBy = listOf("Luke")),
        Pick("Don't Stop Me Now", listOf("Queen"), pickedBy = listOf("Matt", "Elz")),
        Pick("Song 2", listOf("Blur"), pickedBy = listOf("Liam")),
        Pick("Intro", listOf("The xx"), pickedBy = listOf("Elz")),
        Pick("Intro", listOf("Alt-J"), pickedBy = listOf("Matt")),
    )

    private fun piece(name: String) = Clip(name, name, "$name.m4a", REVEAL_CATEGORY)
    private val pieces = listOf(
        piece("intro-1"), piece("intro-2"), piece("intro-3"), piece("crowd"), piece("and"),
        piece("name-Elz"), piece("name-Luke"), piece("name-Liam"), piece("name-Matt"),
        Clip("q01", "q01", "q01.m4a", "Lions Quiz"),
    )

    @Test fun matchesSpotifyMetadataToPicks() {
        val idx = Reveal.Index(picks)
        // Spotify on the phone reports the same title, and all artists comma-separated
        assertEquals(listOf("Luke"), idx.lookup("Wonderwall - Remastered 2014", "Oasis"))
        assertEquals(listOf("Luke"), idx.lookup("Wonderwall", "Oasis"))           // version noise ignored
        assertEquals(listOf("Matt", "Elz"), idx.lookup("Don't Stop Me Now", "Queen, Someone Else"))
        assertEquals(listOf("Liam"), idx.lookup("Song 2", "Blur feat. Nobody"))   // unique title fallback
        assertEquals(listOf("Elz"), idx.lookup("Intro", "The xx"))                // same title, different artist
        assertEquals(listOf("Matt"), idx.lookup("Intro", "Alt-J"))
        assertNull(idx.lookup("Intro", "Someone Else"))                            // ambiguous title: no guess
        assertNull(idx.lookup("Not In The Mix", "Nobody"))
    }

    @Test fun singlePickerGetsLeadInThenName() {
        val plan = Reveal.plan(listOf("Luke"), pieces, Random(1))!!
        assertEquals(2, plan.size)
        assert(plan[0].name.startsWith("intro"))
        assertEquals("name-Luke", plan[1].name)
    }

    @Test fun crowdFavouriteNamesEveryoneWithAndBeforeTheLast() {
        val plan = Reveal.plan(listOf("Matt", "Elz", "Liam"), pieces, Random(1))!!
        assertEquals(listOf("crowd", "name-Matt", "name-Elz", "and", "name-Liam"), plan.map { it.name })
    }

    @Test fun leadInDoesNotRepeatBackToBack() {
        var last: String? = null
        repeat(50) {
            val lead = Reveal.plan(listOf("Luke"), pieces, Random(it), last)!!.first()
            assertNotEquals(last, lead.id)
            last = lead.id
        }
    }

    @Test fun matesAreMatchedLooselyAndMissingNamesAreSkipped() {
        assertEquals("name-Elz", Reveal.plan(listOf("elz"), pieces, Random(1))!!.last().name)
        assertEquals("name-Luke", Reveal.plan(listOf("Luke Rogers"), pieces, Random(1))!!.last().name)
        assertNull(Reveal.plan(listOf("Dave"), pieces, Random(1)))
    }

    @Test fun revealPiecesNeverPlayAsNormalClips() {
        val lib = Library(clips = pieces, categories = DEFAULT_CATEGORIES + Category(REVEAL_CATEGORY))
        repeat(20) {
            val (clip, _) = ClipPicker.pick(lib, 0, Random(it))!!
            assertEquals("Lions Quiz", clip.category)
        }
    }
}
