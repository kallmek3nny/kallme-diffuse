package com.gushypushy.diffusereborn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PaletteHistoryStoreTest {

    @Test
    fun serializeRoundTripPreservesSpecialCharactersAndColors() {
        val original = PaletteSnapshot(
            id = "track\t1|art\\ist",
            title = "Midnight\tRain\n(Remix) \\ Live",
            artist = "Artist\rName",
            colors = listOf(0xFF1A2B3C.toInt(), 0xFFFF8844.toInt(), 0xFF33CCAA.toInt(), 0xFF8844FF.toInt(), 0xFF101820.toInt()),
            timestampMs = 1798500000123L
        )
        val encoded = PaletteHistoryStore.serializeSnapshot(original)
        val decoded = PaletteHistoryStore.deserializeSnapshot(encoded)
        assertNotNull(decoded)
        assertEquals(original, decoded)
    }

    @Test
    fun upsertDeduplicatesMovesToFrontAndCapsAtMaxHistory() {
        var history = emptyList<PaletteSnapshot>()
        for (i in 1..15) {
            val snap = PaletteSnapshot(
                id = "song $i|artist",
                title = "Song $i",
                artist = "Artist",
                colors = listOf(0xFF000000.toInt() or (i * 0x101010)),
                timestampMs = i.toLong()
            )
            history = PaletteHistoryStore.upsertHistory(history, snap, maxSize = 12)
        }
        assertEquals(12, history.size)
        assertEquals("Song 15", history.first().title)
        assertEquals("Song 4", history.last().title)

        // Re-inserting an older track promotes it to index 0 without duplicating.
        val promoted = PaletteSnapshot(
            id = "song 6|artist",
            title = "Song 6",
            artist = "Artist",
            colors = listOf(0xFFABCDEF.toInt()),
            timestampMs = 999L
        )
        val updated = PaletteHistoryStore.upsertHistory(history, promoted, maxSize = 12)
        assertEquals(12, updated.size)
        assertEquals("Song 6", updated.first().title)
        assertEquals(1, updated.count { it.id == "song 6|artist" })

        val roundTrip = PaletteHistoryStore.deserializeHistory(PaletteHistoryStore.serializeHistory(updated))
        assertEquals(updated, roundTrip)
        assertNull(PaletteHistoryStore.deserializeSnapshot("malformed"))
    }
}
