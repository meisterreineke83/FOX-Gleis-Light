package io.github.lightbahn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateCheckTest {
    @Test
    fun `versions are compared number by number`() {
        assertTrue(isNewerVersion("1.2.1", "1.2.0"))
        assertTrue(isNewerVersion("v1.10.0", "1.9.9"), "1.10 ist neuer als 1.9 (nicht als Text vergleichen)")
        assertTrue(isNewerVersion("2.0", "1.9.9"))
        assertFalse(isNewerVersion("1.2.0", "1.2.0"))
        assertFalse(isNewerVersion("1.1.9", "1.2.0"))
        assertFalse(isNewerVersion("1.2", "1.2.0"))
    }

    @Test
    fun `version parts ignore prefix and suffix`() {
        assertEquals(listOf(1, 2, 3), versionParts("v1.2.3"))
        assertEquals(listOf(1, 2, 3), versionParts("1.2.3-beta"))
    }
}
