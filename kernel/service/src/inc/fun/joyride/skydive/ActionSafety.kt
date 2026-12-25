package inc.`fun`.joyride.skydive

/** Code-enforced permission gate for critical OS and system actions (never prompt-only). */
internal data class ApprovalRequest(
    val title: String,
    val detail: String,
    val risk: String,
)

internal object ActionSafety {
    private val CRITICAL_SYSTEM_ACTIONS = setOf(
        "lock_screen",
        "power_dialog",
    )

    private val CRITICAL_DEVICE_COMMANDS = mapOf(
        "developer_settings" to ("Open Developer options?" to "Changing developer settings can break system behavior or app stability."),
        "security_settings" to ("Open Security settings?" to "Modifying security settings can weaken device protection."),
        "privacy_settings" to ("Open Privacy settings?" to "Changing privacy settings affects app data and permission protections."),
        "default_apps_settings" to ("Open Default apps?" to "Changing default handlers alters how calls, links, and apps open."),
        "accessibility_settings" to ("Open Accessibility settings?" to "Turning off or changing Accessibility services can disrupt Joyride or assistive controls."),
        "app_info" to ("Open App info?" to "App info lets you force-stop, uninstall, clear data, or revoke permissions."),
        "ringer_silent" to ("Switch phone to Silent?" to "You could miss urgent calls or alerts while the ringer is silent."),
        "ringer_vibrate" to ("Switch phone to Vibrate?" to "Ringtone audio will be muted while on vibrate."),
        "mute_ring" to ("Mute ringtone volume?" to "You could miss incoming calls while ringtone volume is muted."),
        "share_text" to ("Open Share sheet?" to "This sends the selected text outside the current app."),
        "set_alarm" to ("Set alarm?" to "This creates an alarm in your Clock app."),
        "set_timer" to ("Start timer?" to "This starts a countdown timer in your Clock app."),
        "manage_write_settings" to ("Open Modify system settings?" to "Granting system write access lets Joyride adjust brightness, rotation, and screen timeout."),
    )

    private val CRITICAL_EDITOR_SHORTCUTS = setOf("cut", "paste")

    fun checkSystemAction(action: String): ApprovalRequest? {
        val normalized = action.trim().lowercase()
        return when (normalized) {
            "lock_screen" -> ApprovalRequest(
                title = "Lock screen?",
                detail = "Joyride will lock your phone and end the active session.",
                risk = "System lock",
            )
            "power_dialog" -> ApprovalRequest(
                title = "Open power menu?",
                detail = "This opens Android's restart, shutdown, and emergency menu.",
                risk = "Power control",
            )
            else -> if (normalized in CRITICAL_SYSTEM_ACTIONS) {
                ApprovalRequest("Run $normalized?", "Critical system action requested.", "System action")
            } else null
        }
    }

    fun checkDeviceControl(command: String, value: Int?, text: String?): ApprovalRequest? {
        val cmd = command.trim().lowercase()
        if (cmd == "open_dialer" && !text.isNullOrBlank()) {
            val digits = text.replace(Regex("[^0-9+*#]"), "").take(24)
            if (digits.isNotEmpty()) {
                return ApprovalRequest(
                    title = "Open dialer with number?",
                    detail = "Number: $digits (does not place the call automatically).",
                    risk = "Phone dialer",
                )
            }
        }
        if (cmd == "set_brightness" && value != null && value < 10) {
            return ApprovalRequest(
                title = "Set very low brightness ($value%)?",
                detail = "The screen may become hard to see outdoors or in bright light.",
                risk = "Display visibility",
            )
        }
        if (cmd == "set_screen_timeout" && value != null && value > 300) {
            return ApprovalRequest(
                title = "Set long screen timeout (${value}s)?",
                detail = "Long timeouts increase battery drain and OLED burn-in risk.",
                risk = "Display & battery",
            )
        }
        if (cmd == "share_text" && !text.isNullOrBlank()) {
            val preview = text.trim().take(80)
            return ApprovalRequest(
                title = "Share text outside app?",
                detail = "\"$preview\"",
                risk = "External share",
            )
        }
        if (cmd == "set_alarm" || cmd == "set_timer") {
            val (title, reason) = CRITICAL_DEVICE_COMMANDS.getValue(cmd)
            val detail = buildString {
                if (!text.isNullOrBlank()) append(text.trim().take(60)).append(" · ")
                if (cmd == "set_timer" && value != null) append("${value}s · ")
                append(reason)
            }
            return ApprovalRequest(title, detail, "Clock")
        }
        val entry = CRITICAL_DEVICE_COMMANDS[cmd] ?: return null
        val detail = if (cmd == "app_info" && !text.isNullOrBlank()) {
            "Package: ${text.trim().take(64)}\n${entry.second}"
        } else entry.second
        return ApprovalRequest(title = entry.first, detail = detail, risk = "System control")
    }

    fun checkEditorShortcut(shortcut: String): ApprovalRequest? {
        val key = shortcut.trim().lowercase()
        if (key !in CRITICAL_EDITOR_SHORTCUTS) return null
        return if (key == "cut") {
            ApprovalRequest("Cut selected text?", "This removes the selection from the active field.", "Text edit")
        } else {
            ApprovalRequest("Paste clipboard text?", "This inserts your clipboard content into the active field.", "Clipboard")
        }
    }
}
