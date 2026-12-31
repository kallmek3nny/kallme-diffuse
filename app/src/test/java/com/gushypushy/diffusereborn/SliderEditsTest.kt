package com.gushypushy.diffusereborn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SliderEditsTest {
    @Test fun oneWritePerKeyIncludesFinalTouchSample() {
        val edits = SliderEdits()
        val writes = mutableListOf<Pair<String, Int>>()
        repeat(120) { sample ->
            edits.queue("hue_shift", sample + 1, 0)
            if (sample % 3 == 2) edits.drain { key, value -> writes.add(key to value) }
        }
        assertEquals(40, writes.size)
        assertEquals("hue_shift" to 120, writes.last())
        assertFalse(edits.hasPending)
        edits.queue("hue_shift", 121, 0)
        edits.queue("og_speed", 17, 50)
        edits.drain { key, value -> writes.add(key to value) }
        assertEquals(listOf("hue_shift" to 121, "og_speed" to 17), writes.takeLast(2))
    }

    @Test fun countTracksOnlyCrossingsAndIncludesUnopenedPages() {
        val edits = SliderEdits()
        assertTrue(edits.observe("fluid_detail", 4, 3))
        assertFalse(edits.hasPending)
        assertTrue(edits.queue("og_speed", 17, 50))
        assertFalse(edits.queue("og_speed", 18, 50))
        assertEquals(2, edits.count)
        assertTrue(edits.queue("og_speed", 50, 50))
        assertEquals(1, edits.count)
        assertTrue(edits.isModified("fluid_detail"))
        assertFalse(edits.isModified("og_speed"))
        edits.drain { key, value ->
            assertEquals("og_speed", key)
            assertEquals(50, value)
        }
        assertTrue(edits.observe("fluid_detail", 3, 3))
        assertEquals(0, edits.count)
    }
}
