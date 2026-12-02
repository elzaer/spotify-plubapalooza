package com.campapalooza.clips

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ClipRulesTest {

    private fun lib(vararg clips: Clip, cats: List<Category> = DEFAULT_CATEGORIES) =
        Library(clips = clips.toList(), categories = cats)

    private fun clip(id: String, cat: String) = Clip(id, id, "$id.m4a", cat)

    @Test fun windowWrapsPastMidnight() {
        val r = Rules(startMinute = 600, endMinute = 120) // 10:00–02:00
        assertFalse(ClipPicker.inWindow(9 * 60 + 59, r))
        assertTrue(ClipPicker.inWindow(10 * 60, r))
        assertTrue(ClipPicker.inWindow(23 * 60, r))
        assertTrue(ClipPicker.inWindow(60, r))
        assertFalse(ClipPicker.inWindow(120, r))
        assertTrue(ClipPicker.inWindow(300, Rules(startMinute = 0, endMinute = 0))) // always
    }

    @Test fun beerRunCooldownIsRespected() {
        var l = lib(clip("b1", "Beer Run"), clip("b2", "Beer Run"))
        val rnd = Random(1)
        val first = ClipPicker.pick(l, 0, rnd)!!
        l = first.second
        assertNull("within 60 min", ClipPicker.pick(l, 59 * 60_000L, rnd))
        assertNotNull("after 60 min", ClipPicker.pick(l, 60 * 60_000L, rnd))
    }

    @Test fun everyClipPlaysOnceBeforeAnyRepeat() {
        val ids = (1..6).map { "s$it" }
        var l = lib(*ids.map { clip(it, "Stings") }.toTypedArray())
        val rnd = Random(42)
        val firstRound = mutableListOf<String>()
        repeat(6) {
            val (c, next) = ClipPicker.pick(l, 0, rnd)!!
            firstRound += c.id; l = next
        }
        assertEquals(ids.toSet(), firstRound.toSet())
        // New round doesn't start with the clip that just played.
        val (c, _) = ClipPicker.pick(l, 0, rnd)!!
        assertNotEquals(firstRound.last(), c.id)
    }

    @Test fun disabledClipsAreSkipped() {
        val l = lib(clip("a", "Stings").copy(enabled = false))
        assertNull(ClipPicker.pick(l, 0, Random(1)))
    }

    @Test fun songCounterFiresEveryMinToMaxSongs() {
        val rules = Rules(minSongs = 5, maxSongs = 8)
        val counter = SongCounter(Random(7))
        counter.reset(rules)
        counter.onTrack("first") // baseline: the song playing when we connect doesn't count
        val gaps = mutableListOf<Int>()
        var since = 0
        for (i in 1..400) {
            assertTrue(counter.onTrack("song$i"))
            since++
            if (counter.due) { gaps += since; since = 0; counter.reset(rules) }
        }
        assertTrue(gaps.all { it in 5..8 })
        assertFalse("same song twice isn't counted", counter.onTrack("song400"))
    }
}
