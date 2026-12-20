package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.SessionContextTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionContextTrackerTest {
    @Test fun separatesCurrentTurnActionsFromEarlierCompletedTurns() {
        val tracker = SessionContextTracker(maxHistoryItems = 10)
        tracker.record(1_000L, "open_app", "WhatsApp", "com.android.launcher", true)
        tracker.record(2_000L, "click_element", "Delete", "com.whatsapp", true)

        assertEquals(1, tracker.currentTurnId())
        assertEquals(2, tracker.currentTurnCount())
        assertEquals(0, tracker.earlierTurnCount())

        // Turn finishes -> next user request starts with an empty current_turn_actions list.
        tracker.advanceTurn()
        assertEquals(2, tracker.currentTurnId())
        assertEquals(0, tracker.currentTurnCount())
        assertEquals(2, tracker.earlierTurnCount())

        tracker.record(6_000L, "device_control", "set_brightness(50)", "com.google.android.gm", true)

        val snap = tracker.snapshot(nowMs = 8_000L)
        assertEquals(2, snap.currentTurnId)
        assertEquals(1, snap.currentTurnActions.size)
        assertEquals("current_request", snap.currentTurnActions.single()["scope"])
        assertEquals("device_control", snap.currentTurnActions.single()["tool"])
        assertEquals("com.google.android.gm", snap.currentTurnActions.single()["app"])

        assertEquals(2, snap.earlierCompletedActions.size)
        assertTrue(snap.earlierCompletedActions.all { it["scope"] == "past_completed_request" })
        assertEquals(1, snap.earlierCompletedActions.first()["turns_ago"])
        assertEquals("com.whatsapp", snap.earlierCompletedActions.last()["app"])
        assertEquals(6L, snap.earlierCompletedActions.last()["seconds_ago"])
    }

    @Test fun capsStoredHistoryToMaxItems() {
        val tracker = SessionContextTracker(maxHistoryItems = 3)
        repeat(5) { idx ->
            tracker.record(idx * 1_000L, "click_element", "item-$idx", "com.example", true)
            tracker.advanceTurn()
        }
        val snap = tracker.snapshot(nowMs = 10_000L)
        assertEquals(0, snap.currentTurnActions.size)
        assertEquals(3, snap.earlierCompletedActions.size)
        assertEquals("item-2", snap.earlierCompletedActions.first()["detail"])
        assertEquals("item-4", snap.earlierCompletedActions.last()["detail"])
    }
}
