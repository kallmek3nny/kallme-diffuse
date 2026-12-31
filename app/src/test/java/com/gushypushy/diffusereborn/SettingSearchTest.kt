package com.gushypushy.diffusereborn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingSearchTest {
    private val search = SettingSearch(listOf(
        SettingSearch.Entry(1, 1, "Frame rate", "60 fps", "Tune", "fluid_fps battery"),
        SettingSearch.Entry(2, 3, "Show frame rate", "Off", "System", "debug fps"),
        SettingSearch.Entry(3, 1, "Paused motion", "16%", "Tune", "fluid_idle_speed battery"),
        SettingSearch.Entry(4, 2, "Now-playing overlay", "Off", "Overlays", "widget"),
        SettingSearch.Entry(5, 3, "Power saver", "Off", "System", "battery frame rate")
    ))

    @Test fun labelMatchesComeFirstAndKeepTheirDestination() {
        val hits = search.find(" frame   RATE  ")
        assertEquals(listOf(1, 2, 5), hits.map { it.rowId })
        assertEquals(1, hits.first().page)
        assertEquals("60 fps", hits.first().value)
    }

    @Test fun supportsTabNamesPartialWordsAndAlternateSeparators() {
        assertEquals(2, search.find("FPS system").single().rowId)
        assertEquals(3, search.find("batt idle").single().rowId)
        assertEquals(4, search.find("now_play").single().rowId)
        assertTrue(search.find("unknown setting").isEmpty())
        assertEquals(5, search.find("  ").size)
    }
}
