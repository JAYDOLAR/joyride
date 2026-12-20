package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.SkydiveUiHelpers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkydiveUiHelpersTest {
    @Test fun computesStableFrameHash() {
        val a = byteArrayOf(1, 2, 3, 4, 5)
        val b = byteArrayOf(1, 2, 3, 4, 5)
        val c = byteArrayOf(1, 2, 3, 4, 6)
        assertEquals(SkydiveUiHelpers.frameHash(a), SkydiveUiHelpers.frameHash(b))
        assertNotEquals(SkydiveUiHelpers.frameHash(a), SkydiveUiHelpers.frameHash(c))
    }

    @Test fun mapsRegionsAndNavigationModes() {
        assertEquals("top-left", SkydiveUiHelpers.regionName(100, 100))
        assertEquals("top", SkydiveUiHelpers.regionName(500, 100))
        assertEquals("middle", SkydiveUiHelpers.regionName(500, 500))
        assertEquals("bottom-right", SkydiveUiHelpers.regionName(900, 900))
        assertEquals("gesture", SkydiveUiHelpers.navigationModeName(2))
        assertEquals("three_button", SkydiveUiHelpers.navigationModeName(0))
        assertEquals("unknown", SkydiveUiHelpers.navigationModeName(-1))
    }

    @Test fun distinguishesWrappedVsDistinctButtons() {
        assertTrue(SkydiveUiHelpers.heavilyOverlaps(100, 100, 200, 150, 90, 90, 210, 160))
        assertFalse(SkydiveUiHelpers.heavilyOverlaps(800, 200, 950, 260, 800, 500, 950, 560))
    }

    @Test fun exposesCapabilitiesBasedOnPermissionsAndNavMode() {
        val ready = SkydiveUiHelpers.supportedDeviceControls(canWriteSettings = true)
        assertTrue(ready["display_direct"]!!.contains("set_brightness"))
        val missing = SkydiveUiHelpers.supportedDeviceControls(canWriteSettings = false)
        assertTrue(missing["display_direct"]!!.any { it.contains("needs write_settings") })
        assertTrue(SkydiveUiHelpers.supportedSystemGestures("gesture")["navigation"]!!.contains("gesture_switch_app_left"))
        assertFalse(SkydiveUiHelpers.supportedSystemGestures("three_button")["navigation"]!!.contains("gesture_switch_app_left"))
    }

    @Test fun filtersBoilerplateFromCustomActions() {
        val labels = listOf("Click", "Long click", "Archive", "archive", "Delete", "Scroll forward", "Mark as read", null, "")
        assertEquals(listOf("Archive", "Delete", "Mark as read"), SkydiveUiHelpers.filterCustomActionLabels(labels))
    }

    @Test fun detectsContextualSelectionModeGenerically() {
        val topBarCount = listOf(
            SkydiveUiHelpers.BarCandidate("2", normY = 80, clickable = false),
            SkydiveUiHelpers.BarCandidate("Delete", normY = 80, clickable = true),
            SkydiveUiHelpers.BarCandidate("Forward", normY = 80, clickable = true),
        )
        val detected = SkydiveUiHelpers.detectSelectionMode(topBarCount, selectedNodeCount = 0, checkedNodeCount = 0, checkableCount = 0)
        assertTrue(detected.active)
        assertEquals(2, detected.reportedCount)

        val explicit = SkydiveUiHelpers.detectSelectionMode(
            listOf(SkydiveUiHelpers.BarCandidate("3 selected", normY = 90, clickable = false)),
            selectedNodeCount = 0, checkedNodeCount = 0, checkableCount = 0,
        )
        assertTrue(explicit.active)
        assertEquals(3, explicit.reportedCount)

        val badgeOnlyTop = SkydiveUiHelpers.detectSelectionMode(
            listOf(
                SkydiveUiHelpers.BarCandidate("1", normY = 80, clickable = false),
                SkydiveUiHelpers.BarCandidate("More options", normY = 80, clickable = true),
            ),
            selectedNodeCount = 0, checkedNodeCount = 0, checkableCount = 0,
        )
        assertFalse(badgeOnlyTop.active)

        val idle = SkydiveUiHelpers.detectSelectionMode(
            listOf(SkydiveUiHelpers.BarCandidate("Send", normY = 920, clickable = true)),
            selectedNodeCount = 0, checkedNodeCount = 0, checkableCount = 0,
        )
        assertFalse(idle.active)
    }

    @Test fun detectsVisuallySimilarFramesIgnoringSmallNoise() {
        val base = IntArray(256) { 100 }
        val tinyNoise = base.copyOf().also {
            it[5] = 102
            it[10] = 112 // e.g. blinking caret in 1 cell
        }
        assertTrue(SkydiveUiHelpers.framesVisuallySimilar(base, tinyNoise))

        val dialogAppeared = base.copyOf().also {
            for (i in 80..95) it[i] = 220
        }
        assertFalse(SkydiveUiHelpers.framesVisuallySimilar(base, dialogAppeared))
        assertFalse(SkydiveUiHelpers.framesVisuallySimilar(null, base))
    }
}
