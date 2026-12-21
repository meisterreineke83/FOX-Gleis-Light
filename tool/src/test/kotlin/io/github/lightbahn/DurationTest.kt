package io.github.lightbahn

import kotlin.test.Test
import kotlin.test.assertEquals

class DurationTest {
    private fun leg(from: String, to: String, walking: Boolean = false) = Leg(
        departure = "2026-12-21T$from:00+01:00",
        arrival = "2026-12-21T$to:00+01:00",
        walking = walking,
    )

    @Test
    fun `walks before and after the ride do not count`() {
        val journey = Journey(listOf(leg("20:41", "20:57", true), leg("20:57", "21:16"), leg("21:16", "21:18", true)))
        assertEquals("0:19 h", journey.durationText())
    }

    @Test
    fun `walks between two rides count`() {
        val journey = Journey(listOf(leg("20:50", "20:55"), leg("20:55", "21:00", true), leg("21:05", "21:16")))
        assertEquals("0:26 h", journey.durationText())
    }

    @Test
    fun `a walk only still has a duration`() {
        assertEquals("0:12 h", Journey(listOf(leg("20:00", "20:12", true))).durationText())
    }
}
