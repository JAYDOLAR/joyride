package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.ActionSafety
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ActionSafetyTest {
    @Test fun requiresApprovalOnlyForCriticalSystemActions() {
        assertNull(ActionSafety.checkSystemAction("home"))
        assertNull(ActionSafety.checkSystemAction("back"))
        assertNull(ActionSafety.checkSystemAction("split_screen"))
        assertNull(ActionSafety.checkSystemAction("take_screenshot"))
        assertNotNull(ActionSafety.checkSystemAction("lock_screen"))
        assertNotNull(ActionSafety.checkSystemAction("power_dialog"))
    }

    @Test fun requiresApprovalForRiskyDeviceControlsNotEverydayOnes() {
        assertNull(ActionSafety.checkDeviceControl("volume_up", null, null))
        assertNull(ActionSafety.checkDeviceControl("flashlight_on", null, null))
        assertNull(ActionSafety.checkDeviceControl("wifi_panel", null, null))
        assertNull(ActionSafety.checkDeviceControl("set_brightness", 50, null))
        assertNull(ActionSafety.checkDeviceControl("set_screen_timeout", 60, null))
        assertNull(ActionSafety.checkDeviceControl("open_dialer", null, null))

        assertNotNull(ActionSafety.checkDeviceControl("set_brightness", 3, null))
        assertNotNull(ActionSafety.checkDeviceControl("set_screen_timeout", 600, null))
        assertNotNull(ActionSafety.checkDeviceControl("developer_settings", null, null))
        assertNotNull(ActionSafety.checkDeviceControl("security_settings", null, null))
        assertNotNull(ActionSafety.checkDeviceControl("ringer_silent", null, null))
        assertNotNull(ActionSafety.checkDeviceControl("app_info", null, "com.example.app"))
        assertNotNull(ActionSafety.checkDeviceControl("open_dialer", null, "5551234"))
        assertNotNull(ActionSafety.checkDeviceControl("share_text", null, "Hello"))
        assertNotNull(ActionSafety.checkDeviceControl("set_alarm", null, "07:30 Wake up"))
    }

    @Test fun gatesOnlyDestructiveOrClipboardEditorShortcuts() {
        assertNull(ActionSafety.checkEditorShortcut("select_all"))
        assertNull(ActionSafety.checkEditorShortcut("undo"))
        assertNull(ActionSafety.checkEditorShortcut("word_right"))
        assertNotNull(ActionSafety.checkEditorShortcut("cut"))
        assertNotNull(ActionSafety.checkEditorShortcut("paste"))
    }
}
