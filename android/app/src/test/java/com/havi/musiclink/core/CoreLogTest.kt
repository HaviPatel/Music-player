package com.havi.musiclink.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogTest {

    @Test
    fun entriesAreNewestFirstWithIncreasingIdsAndCapped() {
        val log = CoreLog(capacity = 3)
        repeat(5) { log.i("T", "m$it") }
        val entries = log.entries.value
        assertEquals(listOf("m4", "m3", "m2"), entries.map { it.message })
        assertEquals(listOf(5L, 4L, 3L), entries.map { it.id })

        log.clear()
        log.w("T", "after clear")
        assertTrue(log.entries.value.single().id > 5) // ids stay unique across clear()
    }
}
