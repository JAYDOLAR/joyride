package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.os.Build
import kotlin.math.max
import kotlin.math.min

internal object SkydiveUiHelpers {
    private val SELECTED_COUNT_PATTERN = Regex("""\b(\d{1,3})\s+selected\b|\bselected\s*\(?\s*(\d{1,3})\s*\)?""", RegexOption.IGNORE_CASE)
    private val STANDALONE_COUNT_PATTERN = Regex("""^\d{1,2}$""")
    private val SELECT_ALL_LABELS = setOf("select all", "deselect all", "clear selection", "unselect all")
    private val BULK_ACTION_WORDS = setOf(
        "delete", "remove", "trash", "forward", "share", "copy", "star", "unstar", "pin", "unpin",
        "archive", "unarchive", "mute", "unmute", "move", "label", "mark", "select all", "deselect all",
        "reply", "save", "download", "info", "close", "done", "cancel", "clear selection", "more options",
    )
    private val STANDARD_ACTION_NOISE = setOf(
        "click", "long click", "long-click", "focus", "clear focus", "accessibility focus",
        "clear accessibility focus", "show on screen", "set text", "scroll forward", "scroll backward",
        "scroll up", "scroll down", "scroll left", "scroll right",
        "next at movement granularity", "previous at movement granularity",
        "next html element", "previous html element", "ime enter", "drag", "drop", "cancel drag",
    )

    /** Fast 64-bit FNV-1a hash for skipping duplicate static screenshot frames. */
    fun frameHash(bytes: ByteArray): Long {
        var hash = -3750763034362895579L // 0xcbf29ce484222325
        val prime = 1099511628211L
        for (b in bytes) {
            hash = hash xor (b.toLong() and 0xffL)
            hash *= prime
        }
        return hash
    }

    /**
     * Compares two coarse grayscale content grids (sampled excluding status & nav bars)
     * so live status-bar network speed counters, clock seconds, or JPEG noise never defeat
     * static-frame deduplication while real UI updates always pass through.
     */
    fun framesVisuallySimilar(
        prev: IntArray?,
        next: IntArray?,
        cellTolerance: Int = 6,
        maxChangedCells: Int = 3,
        maxMeanDiff: Double = 2.0,
    ): Boolean {
        if (prev == null || next == null || prev.size != next.size || prev.isEmpty()) return false
        var changed = 0
        var sumDiff = 0L
        for (i in prev.indices) {
            val d = kotlin.math.abs(prev[i] - next[i])
            sumDiff += d
            if (d > cellTolerance) {
                changed++
                if (changed > maxChangedCells) return false
            }
        }
        return (sumDiff.toDouble() / prev.size) <= maxMeanDiff
    }

    /** Human-readable 3x3 screen region from normalized 0..1000 coordinates. */
    fun regionName(normX: Int, normY: Int): String {
        val row = when {
            normY < 333 -> "top"
            normY > 666 -> "bottom"
            else -> "middle"
        }
        val col = when {
            normX < 333 -> "left"
            normX > 666 -> "right"
            else -> ""
        }
        return if (col.isEmpty()) row else "$row-$col"
    }

    /** True if two boxes heavily overlap (same button / parent-child wrapper), not two distinct items. */
    fun heavilyOverlaps(
        l1: Int, t1: Int, r1: Int, b1: Int,
        l2: Int, t2: Int, r2: Int, b2: Int,
    ): Boolean {
        val ix = (min(r1, r2) - max(l1, l2)).coerceAtLeast(0)
        val iy = (min(b1, b2) - max(t1, t2)).coerceAtLeast(0)
        val inter = ix.toLong() * iy.toLong()
        if (inter <= 0L) return false
        val area1 = ((r1 - l1).coerceAtLeast(1)).toLong() * ((b1 - t1).coerceAtLeast(1)).toLong()
        val area2 = ((r2 - l2).coerceAtLeast(1)).toLong() * ((b2 - t2).coerceAtLeast(1)).toLong()
        val minArea = min(area1, area2)
        return inter * 10L >= minArea * 6L
    }

    fun navigationModeName(mode: Int): String = when (mode) {
        0 -> "three_button"
        1 -> "two_button"
        2 -> "gesture"
        else -> "unknown"
    }

    fun supportedDeviceControls(canWriteSettings: Boolean): Map<String, List<String>> = mapOf(
        "audio_hardware" to listOf(
            "volume_up", "volume_down", "mute_media", "unmute_media",
            "ring_volume_up", "ring_volume_down", "mute_ring", "unmute_ring",
            "alarm_volume_up", "alarm_volume_down", "call_volume_up", "call_volume_down",
            "set_media_volume", "set_ring_volume", "set_alarm_volume", "set_call_volume",
            "ringer_normal", "ringer_vibrate", "ringer_silent",
            "flashlight_on", "flashlight_off",
            "media_play_pause", "media_play", "media_pause", "media_stop", "media_next", "media_previous",
        ),
        "display_direct" to (
            if (canWriteSettings) listOf("set_brightness", "set_auto_brightness", "set_auto_rotate", "set_screen_timeout")
            else listOf("set_brightness (needs write_settings)", "set_auto_brightness (needs write_settings)", "set_auto_rotate (needs write_settings)", "set_screen_timeout (needs write_settings)", "manage_write_settings")
        ),
        "clock_and_intents" to listOf(
            "set_alarm", "set_timer", "show_alarms", "show_timers",
            "open_camera", "open_video_camera", "open_calendar", "open_downloads",
            "open_dialer", "web_search", "share_text",
        ),
        "panels_and_settings" to listOf(
            "wifi_panel", "internet_panel", "volume_panel", "nfc_panel",
            "wifi_settings", "mobile_data_settings", "hotspot_settings", "location_settings",
            "airplane_settings", "bluetooth_settings", "display_settings", "sound_settings",
            "dnd_settings", "notification_settings", "battery_settings", "battery_usage",
            "storage_settings", "date_time_settings", "security_settings", "privacy_settings",
            "language_settings", "keyboard_settings", "cast_settings", "vpn_settings",
            "nfc_settings", "default_apps_settings", "developer_settings", "app_settings",
            "accessibility_settings", "app_info",
        ),
    )

    fun supportedSystemGestures(navigationMode: String): Map<String, List<String>> = mapOf(
        "navigation" to if (navigationMode == "gesture") {
            listOf("edge_back_left", "edge_back_right", "gesture_home", "gesture_recents", "gesture_switch_app_left", "gesture_switch_app_right")
        } else {
            listOf("edge_back_left", "edge_back_right", "gesture_home", "gesture_recents")
        },
        "shade_and_multitouch" to listOf(
            "gesture_notifications", "gesture_quick_settings",
            "pinch_in", "pinch_out", "two_finger_swipe",
            "three_finger_swipe_down", "three_finger_swipe_up", "three_finger_swipe_left", "three_finger_swipe_right",
            "hold_and_drag", "custom_gesture",
        ),
    )

    /** Keeps concise, non-boilerplate Accessibility action labels (custom app actions + useful standard ones). */
    fun filterCustomActionLabels(rawLabels: List<String?>, limit: Int = 6): List<String> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<String>(limit)
        for (raw in rawLabels) {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty() || clean.length > 40) continue
            val lower = clean.lowercase()
            if (lower in STANDARD_ACTION_NOISE) continue
            if (seen.add(lower)) {
                out.add(clean)
                if (out.size >= limit) break
            }
        }
        return out
    }

    internal data class BarCandidate(val label: String, val normY: Int, val clickable: Boolean)
    internal data class SelectionDetection(val active: Boolean, val reportedCount: Int)

    /**
     * Detects active multi-select / contextual Action Mode across Android apps from generic signals
     * (toolbar count + bulk action icon, "N selected", "Select all", or selected/checked rows).
     */
    fun detectSelectionMode(
        items: List<BarCandidate>,
        selectedNodeCount: Int,
        checkedNodeCount: Int,
        checkableCount: Int,
    ): SelectionDetection {
        var explicitPhraseCount = 0
        var topNumericCount = 0
        var hasSelectAll = false
        var topBarActionCount = 0
        var barActionCount = 0
        for (item in items) {
            val trimmed = item.label.trim()
            if (trimmed.isEmpty()) continue
            val lower = trimmed.lowercase()
            if (lower in SELECT_ALL_LABELS) hasSelectAll = true
            val match = SELECTED_COUNT_PATTERN.find(trimmed)
            if (match != null) {
                val n = (match.groupValues[1].ifEmpty { match.groupValues[2] }).toIntOrNull() ?: 0
                if (n > explicitPhraseCount) explicitPhraseCount = n
            }
            if (item.normY <= 165 && STANDALONE_COUNT_PATTERN.matches(trimmed)) {
                val n = trimmed.toIntOrNull() ?: 0
                if (n in 1..99 && n > topNumericCount) topNumericCount = n
            }
            if (item.clickable && (item.normY <= 165 || item.normY >= 860)) {
                if (BULK_ACTION_WORDS.any { lower == it || lower.startsWith("$it ") || lower.contains(" $it") }) {
                    barActionCount++
                    if (item.normY <= 165) topBarActionCount++
                }
            }
        }
        val topActionMode = topNumericCount > 0 && topBarActionCount >= 2
        val active = explicitPhraseCount > 0 ||
            hasSelectAll ||
            topActionMode ||
            selectedNodeCount > 0 ||
            (checkedNodeCount >= 1 && checkableCount >= 2 && barActionCount >= 1)
        val effectiveCount = if (!active) 0 else maxOf(
            explicitPhraseCount,
            if (topActionMode) topNumericCount else 0,
            selectedNodeCount,
        )
        return SelectionDetection(active = active, reportedCount = effectiveCount)
    }

    fun globalActionName(actionId: Int): String? = when (actionId) {
        AccessibilityService.GLOBAL_ACTION_BACK -> "back"
        AccessibilityService.GLOBAL_ACTION_HOME -> "home"
        AccessibilityService.GLOBAL_ACTION_RECENTS -> "recents"
        AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS -> "notifications"
        AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS -> "quick_settings"
        AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE -> "dismiss_notification_shade"
        AccessibilityService.GLOBAL_ACTION_POWER_DIALOG -> "power_dialog"
        AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN -> "lock_screen"
        AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT -> "take_screenshot"
        AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN -> "split_screen"
        AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS -> "all_apps"
        AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_BUTTON -> "accessibility_button"
        AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_BUTTON_CHOOSER -> "accessibility_button_chooser"
        AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT -> "accessibility_shortcut"
        AccessibilityService.GLOBAL_ACTION_KEYCODE_HEADSETHOOK -> "headset_hook"
        AccessibilityService.GLOBAL_ACTION_DPAD_UP -> "dpad_up"
        AccessibilityService.GLOBAL_ACTION_DPAD_DOWN -> "dpad_down"
        AccessibilityService.GLOBAL_ACTION_DPAD_LEFT -> "dpad_left"
        AccessibilityService.GLOBAL_ACTION_DPAD_RIGHT -> "dpad_right"
        AccessibilityService.GLOBAL_ACTION_DPAD_CENTER -> "dpad_center"
        else -> if (Build.VERSION.SDK_INT >= 36) {
            when (actionId) {
                AccessibilityService.GLOBAL_ACTION_MENU -> "menu"
                AccessibilityService.GLOBAL_ACTION_MEDIA_PLAY_PAUSE -> "media_play_pause"
                else -> null
            }
        } else null
    }
}
