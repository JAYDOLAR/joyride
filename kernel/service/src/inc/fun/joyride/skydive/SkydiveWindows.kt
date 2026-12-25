package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.InputMethod
import android.app.ActivityManager
import android.app.DownloadManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.SearchManager
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Path
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.*
import android.view.inputmethod.EditorInfo
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.StartWidget
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

class SkydiveWindows : AccessibilityService() {
    private val screenshotExecutor = Executors.newSingleThreadExecutor { Thread(it, "Joyride-screenshot") }
    companion object {
        private const val MAX_TREE_NODES = 900
        private const val MAX_ELEMENTS = 180
        private const val MAX_TREE_DEPTH = 32
        private const val MAX_LABEL_LEN = 100
        private const val APP_CACHE_MS = 10_000L
        var instance: SkydiveWindows? = null
            private set
    }
    private val shortcutCallback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            val active = SkydiveForeground.active
            if (active != null) {
                active.end()
            } else {
                val launch = Intent().setClassName(this@SkydiveWindows, "$packageName.WidgetStart")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { startActivity(launch) }
                    .onFailure { Log.w("Joyride", "Accessibility shortcut could not launch Joyride", it) }
            }
        }
    }
    override fun onServiceConnected() {
        instance = this
        JoyrideLog.init(this)
        runCatching { accessibilityButtonController.registerAccessibilityButtonCallback(shortcutCallback) }
        // Restore Joy if Android killed the previous process before the session could end.
        StartWidget.refresh(this)
        MainActivity.update()
    }
    override fun onUnbind(intent: Intent): Boolean {
        runCatching { accessibilityButtonController.unregisterAccessibilityButtonCallback(shortcutCallback) }
        dismissEndAlert()
        binding = null
        instance = null
        SkydiveForeground.active?.end()
        MainActivity.update()
        return super.onUnbind(intent)
    }
    override fun onInterrupt() { SkydiveForeground.active?.end() }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val active = SkydiveForeground.active ?: return
        if (event.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) active.interruptInput()
        active.observe()
    }

    fun screenshotJpeg(
        width: Int,
        height: Int,
        quality: Int = 75,
        done: (ByteArray?, IntArray?, String?, Boolean) -> Unit,
    ) {
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, screenshotExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    var hardware: Bitmap? = null
                    var scaled: Bitmap? = null
                    val image = try {
                        val source = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            ?: throw IllegalStateException("Could not read screenshot")
                        hardware = source
                        val bitmap = Bitmap.createScaledBitmap(source, width, height, true)
                        scaled = bitmap
                        java.io.ByteArrayOutputStream().use { output ->
                            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output))
                                throw IllegalStateException("Could not encode screenshot")
                            output.toByteArray()
                        }
                    } catch (failure: RuntimeException) {
                        Log.w("Joyride", "Could not capture screen image", failure)
                        null
                    } finally {
                        if (scaled != null && scaled !== hardware) scaled.recycle()
                        buffer.close()
                    }
                    if (image == null) done(null, null, "Could not capture the screen", false)
                    else done(image, computeContentLumaGrid(image), null, false)
                }

                override fun onFailure(errorCode: Int) {
                    if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        JoyrideLog.d("ui.screenshot.throttled", "code=$errorCode")
                        done(null, null, null, true)
                    } else {
                        JoyrideLog.w("ui.screenshot.failed", "code=$errorCode")
                        done(null, null, "Could not capture the screen", false)
                    }
                }
            })
        } catch (failure: RuntimeException) {
            Log.w("Joyride", "Accessibility screenshot request failed", failure)
            done(null, null, "Could not capture the screen", false)
        }
    }

    /** Samples a 16x16 luma grid over y=8%..93% (skipping live status bar & gesture bar). */
    private fun computeContentLumaGrid(jpeg: ByteArray): IntArray? {
        return runCatching {
            val opts = BitmapFactory.Options().apply { inSampleSize = 16 }
            val thumb = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return null
            try {
                val tw = thumb.width
                val th = thumb.height
                if (tw < 4 || th < 8) return null
                val yStart = (th * 0.08f).toInt().coerceIn(0, th - 2)
                val yEnd = (th * 0.93f).toInt().coerceIn(yStart + 1, th - 1)
                val grid = IntArray(256)
                var idx = 0
                for (gy in 0 until 16) {
                    val y = yStart + ((yEnd - yStart) * gy) / 15
                    for (gx in 0 until 16) {
                        val x = ((tw - 1) * gx) / 15
                        val p = thumb.getPixel(x, y)
                        val r = (p shr 16) and 0xff
                        val g = (p shr 8) and 0xff
                        val b = p and 0xff
                        grid[idx++] = (r * 30 + g * 59 + b * 11) / 100
                    }
                }
                grid
            } finally {
                thumb.recycle()
            }
        }.getOrNull()
    }

    data class AppEntry(val label: String, val packageName: String)

    private data class CachedElement(
        val id: Int,
        val pkg: String,
        val text: String,
        val desc: String,
        val hint: String,
        val bounds: Rect,
        val clickable: Boolean,
        val editable: Boolean,
    )

    private val main = Handler(Looper.getMainLooper())
    private var lastElementsPkg = ""
    private var lastElements: List<CachedElement> = emptyList()
    private var cachedApps: List<AppEntry> = emptyList()
    private var cachedAppsAt = 0L

    fun foregroundPackage(): String =
        runCatching { windows.firstOrNull { it.isFocused }?.root?.packageName?.toString().orEmpty() }.getOrDefault("")

    fun installedApps(forceRefresh: Boolean = false): List<AppEntry> {
        val now = SystemClock.elapsedRealtime()
        if (!forceRefresh && cachedApps.isNotEmpty() && now - cachedAppsAt < APP_CACHE_MS) {
            return cachedApps
        }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = packageManager.queryIntentActivities(
            launcher, PackageManager.ResolveInfoFlags.of(0L)
        )
        val result = activities
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == packageName) return@mapNotNull null
                val label = info.loadLabel(packageManager).toString().trim()
                    .takeIf { it.isNotEmpty() } ?: pkg
                AppEntry(label, pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
        cachedApps = result
        cachedAppsAt = now
        return result
    }

    fun openUrl(rawUrl: String): Pair<Boolean, String> {
        val trimmed = rawUrl.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
            ?: return false to "Invalid URL."
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return false to "Only http and https URLs are supported."
        }
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true to "Opened $trimmed."
        } catch (failure: RuntimeException) {
            Log.w("Joyride", "Could not open URL", failure)
            false to "No app available to open that URL."
        }
    }

    fun deviceState(): Map<String, Any> {
        val state = mutableMapOf<String, Any>()
        val now = Date()
        state["local_time"] = SimpleDateFormat("HH:mm:ss", Locale.US).format(now)
        state["local_date"] = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        state["day_of_week"] = SimpleDateFormat("EEEE", Locale.US).format(now)
        state["timezone"] = TimeZone.getDefault().id

        val power = getSystemService(PowerManager::class.java)
        val keyguard = getSystemService(KeyguardManager::class.java)
        val wm = getSystemService(WindowManager::class.java)
        val bounds = wm?.maximumWindowMetrics?.bounds
        val displayMap = mutableMapOf<String, Any>(
            "screen_on" to (power?.isInteractive == true),
            "locked" to (keyguard?.isKeyguardLocked == true),
            "battery_saver" to (power?.isPowerSaveMode == true),
            "orientation" to if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                "landscape" else "portrait",
        )
        if (bounds != null) {
            displayMap["width_px"] = bounds.width()
            displayMap["height_px"] = bounds.height()
        }
        runCatching {
            displayMap["brightness_0_255"] = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            val mode = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE)
            displayMap["auto_brightness"] = (mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
        }
        runCatching {
            displayMap["auto_rotate"] = Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION) == 1
        }
        runCatching {
            displayMap["screen_timeout_sec"] = Settings.System.getInt(contentResolver, Settings.System.SCREEN_OFF_TIMEOUT) / 1000
        }
        state["display"] = displayMap

        val sysInfo = mutableMapOf<String, Any>()
        runCatching {
            sysInfo["airplane_mode"] = Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        }
        runCatching {
            sysInfo["location_enabled"] = getSystemService(LocationManager::class.java)?.isLocationEnabled == true
        }
        runCatching {
            sysInfo["thermal_status"] = when (power?.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "none"
                PowerManager.THERMAL_STATUS_LIGHT -> "light"
                PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                PowerManager.THERMAL_STATUS_SEVERE -> "severe"
                PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
                else -> "unknown"
            }
        }
        runCatching {
            val am = getSystemService(ActivityManager::class.java)
            if (am != null) {
                val mem = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mem)
                sysInfo["ram_free_mb"] = mem.availMem / 1_048_576L
                sysInfo["ram_total_mb"] = mem.totalMem / 1_048_576L
            }
        }
        runCatching {
            sysInfo["can_write_settings"] = Settings.System.canWrite(this)
        }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            sysInfo["can_change_dnd"] = nm?.isNotificationPolicyAccessGranted == true
        }
        if (sysInfo.isNotEmpty()) state["system"] = sysInfo

        val battery = mutableMapOf<String, Any>()
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) battery["percent"] = (level * 100) / scale
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        battery["charging"] = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        battery["status"] = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
            BatteryManager.BATTERY_STATUS_FULL -> "full"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "not_charging"
            else -> "unknown"
        }
        battery["plugged"] = when (batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            BatteryManager.BATTERY_PLUGGED_DOCK -> "dock"
            else -> "none"
        }
        state["battery"] = battery

        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val network = mutableMapOf<String, Any>("connected" to (caps != null))
        if (caps != null) {
            val types = ArrayList<String>()
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) types.add("wifi")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) types.add("cellular")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) types.add("ethernet")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) types.add("vpn")
            network["transports"] = types
            network["internet_validated"] = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        state["network"] = network

        val audio = getSystemService(AudioManager::class.java)
        if (audio != null) {
            val nm = getSystemService(NotificationManager::class.java)
            val outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val btConnected = outs.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
            val wiredConnected = outs.any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            state["audio"] = mapOf(
                "ringer_mode" to when (audio.ringerMode) {
                    AudioManager.RINGER_MODE_SILENT -> "silent"
                    AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                    else -> "normal"
                },
                "dnd_active" to ((nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL)
                    != NotificationManager.INTERRUPTION_FILTER_ALL),
                "media_volume" to audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                "media_max" to audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                "ring_volume" to audio.getStreamVolume(AudioManager.STREAM_RING),
                "ring_max" to audio.getStreamMaxVolume(AudioManager.STREAM_RING),
                "alarm_volume" to audio.getStreamVolume(AudioManager.STREAM_ALARM),
                "alarm_max" to audio.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                "call_volume" to audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL),
                "call_max" to audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL),
                "bluetooth_audio_connected" to btConnected,
                "wired_headset_connected" to wiredConnected,
                "music_playing" to audio.isMusicActive,
            )
        }

        runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            val freeGb = Math.round((stat.availableBytes / 1_073_741_824.0) * 10.0) / 10.0
            val totalGb = Math.round((stat.totalBytes / 1_073_741_824.0) * 10.0) / 10.0
            state["storage"] = mapOf("free_gb" to freeGb, "total_gb" to totalGb)
        }

        val focusedPkg = windows.firstOrNull { it.isFocused }?.root?.packageName?.toString().orEmpty()
        val focusedLabel = if (focusedPkg.isNotEmpty()) {
            runCatching {
                val ai = packageManager.getApplicationInfo(focusedPkg, 0)
                packageManager.getApplicationLabel(ai).toString()
            }.getOrDefault(focusedPkg)
        } else ""
        val navMode = runCatching {
            SkydiveUiHelpers.navigationModeName(
                Settings.Secure.getInt(contentResolver, "navigation_mode", -1)
            )
        }.getOrDefault("unknown")
        val supportedActions = runCatching {
            systemActions.map { action ->
                val known = SkydiveUiHelpers.globalActionName(action.id)
                val label = action.label?.toString()?.trim().orEmpty()
                if (known != null) known else "action_id:${action.id}" + (if (label.isNotEmpty()) " ($label)" else "")
            }.distinct().sorted()
        }.getOrDefault(emptyList())
        val canWriteSettings = runCatching { Settings.System.canWrite(this) }.getOrDefault(false)
        state["device"] = mapOf(
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "android_version" to Build.VERSION.RELEASE,
            "sdk" to Build.VERSION.SDK_INT,
            "foreground_package" to focusedPkg,
            "foreground_app" to focusedLabel,
            "navigation_mode" to navMode,
            "supported_system_actions" to supportedActions,
            "supported_system_gestures" to SkydiveUiHelpers.supportedSystemGestures(navMode),
            "supported_device_controls" to SkydiveUiHelpers.supportedDeviceControls(canWriteSettings),
            "direct_routing_hint" to "Prefer device_control, system_action (including action_id:<id>), system_gesture, open_app, open_url, or element custom_actions over manual screen navigation whenever they solve the request directly.",
        )
        return state
    }

    fun deviceControl(command: String, value: Int?, textArg: String? = null): Pair<Boolean, String> {
        val audio = getSystemService(AudioManager::class.java)
        fun adjustStream(stream: Int, direction: Int, label: String): Pair<Boolean, String> {
            val am = audio ?: return false to "Audio service unavailable."
            am.adjustStreamVolume(stream, direction, AudioManager.FLAG_SHOW_UI)
            val cur = am.getStreamVolume(stream)
            val max = am.getStreamMaxVolume(stream)
            return true to "$label volume is now $cur/$max."
        }
        fun setStreamPercent(stream: Int, label: String): Pair<Boolean, String> {
            val am = audio ?: return false to "Audio service unavailable."
            val pct = (value ?: return false to "Provide value (0-100) for $command.").coerceIn(0, 100)
            val max = am.getStreamMaxVolume(stream)
            val target = Math.round((pct / 100.0) * max).toInt().coerceIn(0, max)
            am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            return true to "Set $label volume to $pct% ($target/$max)."
        }
        fun dispatchMediaKey(keyCode: Int, label: String): Pair<Boolean, String> {
            val am = audio ?: return false to "Audio service unavailable."
            val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
            val up = KeyEvent(KeyEvent.ACTION_UP, keyCode)
            am.dispatchMediaKeyEvent(down)
            am.dispatchMediaKeyEvent(up)
            return true to "Sent $label."
        }
        fun setFlashlight(on: Boolean): Pair<Boolean, String> {
            val cm = getSystemService(CameraManager::class.java)
                ?: return false to "Camera service unavailable."
            return try {
                val id = cm.cameraIdList.firstOrNull { camId ->
                    val chars = cm.getCameraCharacteristics(camId)
                    chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                        chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                } ?: cm.cameraIdList.firstOrNull { camId ->
                    cm.getCameraCharacteristics(camId).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: return false to "No flashlight available on this device."
                cm.setTorchMode(id, on)
                true to if (on) "Flashlight turned on." else "Flashlight turned off."
            } catch (failure: Exception) {
                Log.w("Joyride", "Flashlight control failed", failure)
                false to "Could not toggle flashlight."
            }
        }
        fun openSettings(action: String, label: String): Pair<Boolean, String> {
            return try {
                startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true to "Opened $label."
            } catch (failure: RuntimeException) {
                Log.w("Joyride", "Could not open $label", failure)
                false to "Could not open $label on this device."
            }
        }
        fun openIntent(intent: Intent, label: String): Pair<Boolean, String> {
            return try {
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true to "Opened $label."
            } catch (failure: RuntimeException) {
                Log.w("Joyride", "Could not open $label", failure)
                false to "Could not open $label on this device."
            }
        }
        fun setRingerMode(mode: Int, label: String): Pair<Boolean, String> {
            val am = audio ?: return false to "Audio service unavailable."
            return try {
                am.ringerMode = mode
                true to "Set ringer mode to $label."
            } catch (_: SecurityException) {
                openSettings(Settings.ACTION_SOUND_SETTINGS, "Sound settings (DND access needed to change ringer to $label)")
            }
        }
        fun requireWriteSettings(): Pair<Boolean, String>? {
            if (Settings.System.canWrite(this)) return null
            openIntent(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", packageName, null)),
                "Modify system settings permission",
            )
            return false to "Grant 'Modify system settings' to Joyride on the opened screen, then try again."
        }
        return when (command) {
            "volume_up" -> adjustStream(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, "Media")
            "volume_down" -> adjustStream(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, "Media")
            "mute_media" -> adjustStream(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, "Media")
            "unmute_media" -> adjustStream(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, "Media")
            "ring_volume_up" -> adjustStream(AudioManager.STREAM_RING, AudioManager.ADJUST_RAISE, "Ring")
            "ring_volume_down" -> adjustStream(AudioManager.STREAM_RING, AudioManager.ADJUST_LOWER, "Ring")
            "mute_ring" -> adjustStream(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, "Ring")
            "unmute_ring" -> adjustStream(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, "Ring")
            "alarm_volume_up" -> adjustStream(AudioManager.STREAM_ALARM, AudioManager.ADJUST_RAISE, "Alarm")
            "alarm_volume_down" -> adjustStream(AudioManager.STREAM_ALARM, AudioManager.ADJUST_LOWER, "Alarm")
            "call_volume_up" -> adjustStream(AudioManager.STREAM_VOICE_CALL, AudioManager.ADJUST_RAISE, "Call")
            "call_volume_down" -> adjustStream(AudioManager.STREAM_VOICE_CALL, AudioManager.ADJUST_LOWER, "Call")
            "set_media_volume" -> setStreamPercent(AudioManager.STREAM_MUSIC, "media")
            "set_ring_volume" -> setStreamPercent(AudioManager.STREAM_RING, "ring")
            "set_alarm_volume" -> setStreamPercent(AudioManager.STREAM_ALARM, "alarm")
            "set_call_volume" -> setStreamPercent(AudioManager.STREAM_VOICE_CALL, "call")
            "ringer_normal" -> setRingerMode(AudioManager.RINGER_MODE_NORMAL, "normal")
            "ringer_vibrate" -> setRingerMode(AudioManager.RINGER_MODE_VIBRATE, "vibrate")
            "ringer_silent" -> setRingerMode(AudioManager.RINGER_MODE_SILENT, "silent")
            "flashlight_on" -> setFlashlight(true)
            "flashlight_off" -> setFlashlight(false)
            "media_play_pause" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "play/pause")
            "media_play" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY, "play")
            "media_pause" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE, "pause")
            "media_stop" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_STOP, "stop")
            "media_next" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "next track")
            "media_previous" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "previous track")
            "wifi_panel" -> openSettings(Settings.Panel.ACTION_WIFI, "Wi-Fi panel")
            "internet_panel" -> openSettings(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, "Internet panel")
            "volume_panel" -> openSettings(Settings.Panel.ACTION_VOLUME, "Volume panel")
            "nfc_panel" -> openSettings(Settings.Panel.ACTION_NFC, "NFC panel")
            "wifi_settings" -> openSettings(Settings.ACTION_WIFI_SETTINGS, "Wi-Fi settings")
            "mobile_data_settings" -> openSettings(Settings.ACTION_DATA_ROAMING_SETTINGS, "Mobile data settings")
            "hotspot_settings" -> openSettings(Settings.ACTION_WIRELESS_SETTINGS, "Network & hotspot settings")
            "location_settings" -> openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS, "Location settings")
            "airplane_settings" -> openSettings(Settings.ACTION_AIRPLANE_MODE_SETTINGS, "Airplane mode settings")
            "bluetooth_settings" -> openSettings(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth settings")
            "display_settings" -> openSettings(Settings.ACTION_DISPLAY_SETTINGS, "Display settings")
            "sound_settings" -> openSettings(Settings.ACTION_SOUND_SETTINGS, "Sound settings")
            "dnd_settings" -> openSettings(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS, "Do Not Disturb settings")
            "notification_settings" -> openSettings(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS, "Notification settings")
            "battery_settings" -> openSettings(Settings.ACTION_BATTERY_SAVER_SETTINGS, "Battery saver settings")
            "battery_usage" -> openSettings(Intent.ACTION_POWER_USAGE_SUMMARY, "Battery usage")
            "storage_settings" -> openSettings(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "Storage settings")
            "date_time_settings" -> openSettings(Settings.ACTION_DATE_SETTINGS, "Date & time settings")
            "security_settings" -> openSettings(Settings.ACTION_SECURITY_SETTINGS, "Security settings")
            "privacy_settings" -> openSettings(Settings.ACTION_PRIVACY_SETTINGS, "Privacy settings")
            "language_settings" -> openSettings(Settings.ACTION_LOCALE_SETTINGS, "Language settings")
            "keyboard_settings" -> openSettings(Settings.ACTION_INPUT_METHOD_SETTINGS, "Keyboard settings")
            "cast_settings" -> openSettings(Settings.ACTION_CAST_SETTINGS, "Cast settings")
            "vpn_settings" -> openSettings(Settings.ACTION_VPN_SETTINGS, "VPN settings")
            "nfc_settings" -> openSettings(Settings.ACTION_NFC_SETTINGS, "NFC settings")
            "default_apps_settings" -> openSettings(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, "Default apps settings")
            "developer_settings" -> openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, "Developer options")
            "app_settings" -> openSettings(Settings.ACTION_APPLICATION_SETTINGS, "App settings")
            "accessibility_settings" -> openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS, "Accessibility settings")
            "app_info" -> {
                val targetPkg = textArg?.trim()?.takeIf { it.isNotEmpty() }
                    ?: windows.firstOrNull { it.isFocused }?.root?.packageName?.toString()
                    ?: return false to "No package specified and no focused app found."
                openIntent(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", targetPkg, null)),
                    "App info for $targetPkg",
                )
            }
            "set_brightness" -> {
                val pct = (value ?: return false to "Provide value (0-100) for set_brightness.").coerceIn(0, 100)
                requireWriteSettings()?.let { return it }
                val raw = ((pct / 100.0) * 255.0).toInt().coerceIn(0, 255)
                runCatching {
                    Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, raw)
                    true to "Set screen brightness to $pct%."
                }.getOrElse { false to "Android rejected changing brightness." }
            }
            "set_auto_brightness" -> {
                val on = (value ?: 1) != 0
                requireWriteSettings()?.let { return it }
                runCatching {
                    val mode = if (on) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
                    true to if (on) "Enabled auto-brightness." else "Disabled auto-brightness."
                }.getOrElse { false to "Android rejected changing auto-brightness." }
            }
            "set_auto_rotate" -> {
                val on = (value ?: 1) != 0
                requireWriteSettings()?.let { return it }
                runCatching {
                    Settings.System.putInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0)
                    true to if (on) "Enabled auto-rotate." else "Disabled auto-rotate."
                }.getOrElse { false to "Android rejected changing auto-rotate." }
            }
            "set_screen_timeout" -> {
                val seconds = (value ?: return false to "Provide value in seconds (15-600) for set_screen_timeout.").coerceIn(15, 600)
                requireWriteSettings()?.let { return it }
                runCatching {
                    Settings.System.putInt(contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, seconds * 1000)
                    true to "Set screen timeout to ${seconds}s."
                }.getOrElse { false to "Android rejected changing screen timeout." }
            }
            "manage_write_settings" -> openIntent(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", packageName, null)),
                "Modify system settings permission",
            )
            "set_alarm" -> {
                val hhmm = value ?: return false to "Provide value as HHMM (e.g. 730 for 07:30, 2215 for 22:15)."
                val hour = hhmm / 100
                val minute = hhmm % 100
                if (hour !in 0..23 || minute !in 0..59) {
                    return false to "Invalid alarm time $hhmm; use HHMM (hour 0-23, minute 0-59)."
                }
                val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                if (!textArg.isNullOrBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, textArg.trim().take(80))
                openIntent(intent, "Alarm for %02d:%02d".format(Locale.US, hour, minute))
            }
            "set_timer" -> {
                val seconds = (value ?: return false to "Provide timer duration in seconds (1-86400).").coerceIn(1, 86_400)
                val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                if (!textArg.isNullOrBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, textArg.trim().take(80))
                openIntent(intent, "Timer (${seconds}s)")
            }
            "show_alarms" -> openIntent(Intent(AlarmClock.ACTION_SHOW_ALARMS), "Alarms")
            "show_timers" -> openIntent(Intent(AlarmClock.ACTION_SHOW_TIMERS), "Timers")
            "open_camera" -> openIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), "Camera")
            "open_video_camera" -> openIntent(Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA), "Video camera")
            "open_calendar" -> openIntent(
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR),
                "Calendar",
            )
            "open_downloads" -> openIntent(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS), "Downloads")
            "open_dialer" -> {
                val digits = textArg?.replace(Regex("[^0-9+*#]"), "").orEmpty()
                val uri = if (digits.isNotEmpty()) Uri.fromParts("tel", digits, null) else null
                openIntent(Intent(Intent.ACTION_DIAL, uri), if (digits.isNotEmpty()) "Dialer ($digits)" else "Dialer")
            }
            "web_search" -> {
                val query = textArg?.trim().orEmpty()
                if (query.isEmpty()) return false to "Provide search text for web_search."
                openIntent(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query), "Web search")
            }
            "share_text" -> {
                val body = textArg?.trim().orEmpty()
                if (body.isEmpty()) return false to "Provide text to share."
                val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body)
                openIntent(Intent.createChooser(share, "Share"), "Share sheet")
            }
            else -> false to "Unsupported device control: $command."
        }
    }

    fun openApp(query: String): Pair<AppEntry?, String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null to "App name or package name is required."
        val apps = installedApps()
        val lower = trimmed.lowercase()
        val matches = apps.filter { it.packageName.equals(trimmed, ignoreCase = true) }
            .ifEmpty { apps.filter { it.label.equals(trimmed, ignoreCase = true) } }
            .ifEmpty { apps.filter { it.label.lowercase().startsWith(lower) } }
            .ifEmpty { apps.filter { it.label.lowercase().contains(lower) || it.packageName.lowercase().contains(lower) } }
        val app = when {
            matches.isEmpty() -> return null to "No installed app matched \"$trimmed\"."
            matches.size > 1 -> {
                val names = matches.take(5).joinToString(", ") { "${it.label} (${it.packageName})" }
                return null to "Multiple apps matched \"$trimmed\": $names. Specify the exact package name."
            }
            else -> matches.single()
        }
        val intent = packageManager.getLaunchIntentForPackage(app.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return null to "${app.label} cannot be launched."
        return try {
            startActivity(intent)
            app to "Opened ${app.label}."
        } catch (failure: RuntimeException) {
            Log.w("Joyride", "Could not open app ${app.packageName}", failure)
            null to "Android could not open ${app.label}."
        }
    }

    fun systemAction(name: String, done: (Boolean, String) -> Unit) {
        val normalized = name.trim().lowercase()
        if (normalized.startsWith("action_id:")) {
            val id = normalized.removePrefix("action_id:").substringBefore(" ").toIntOrNull()
                ?: return done(false, "Invalid action_id.")
            val ok = performGlobalAction(id)
            return done(ok, if (ok) "Performed system action $id." else "Android rejected system action $id.")
        }
        val dynamicMatch = runCatching {
            systemActions.firstOrNull { it.label?.toString()?.trim()?.equals(name.trim(), ignoreCase = true) == true }
        }.getOrNull()
        val global = when (normalized) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "dismiss_notification_shade" -> GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE
            "power_dialog" -> GLOBAL_ACTION_POWER_DIALOG
            "lock_screen" -> GLOBAL_ACTION_LOCK_SCREEN
            "take_screenshot" -> GLOBAL_ACTION_TAKE_SCREENSHOT
            "toggle_split_screen", "split_screen" -> GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            "accessibility_button" -> GLOBAL_ACTION_ACCESSIBILITY_BUTTON
            "accessibility_button_chooser" -> GLOBAL_ACTION_ACCESSIBILITY_BUTTON_CHOOSER
            "accessibility_shortcut" -> GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT
            "headset_hook" -> GLOBAL_ACTION_KEYCODE_HEADSETHOOK
            "dpad_up" -> GLOBAL_ACTION_DPAD_UP
            "dpad_down" -> GLOBAL_ACTION_DPAD_DOWN
            "dpad_left" -> GLOBAL_ACTION_DPAD_LEFT
            "dpad_right" -> GLOBAL_ACTION_DPAD_RIGHT
            "dpad_center" -> GLOBAL_ACTION_DPAD_CENTER
            "menu" -> if (Build.VERSION.SDK_INT >= 36) GLOBAL_ACTION_MENU else null
            "media_play_pause" -> if (Build.VERSION.SDK_INT >= 36) GLOBAL_ACTION_MEDIA_PLAY_PAUSE else null
            else -> null
        }
        if (global != null) {
            val ok = performGlobalAction(global)
            if (ok) return done(true, "Performed $normalized.")
            if (normalized == "toggle_split_screen" || normalized == "split_screen") {
                return tryRecentsSplitScreen(done)
            }
            if (normalized == "all_apps") {
                // Handled below via launcher intent fallback.
            } else {
                return done(false, "Android rejected system action $normalized on this device.")
            }
        }
        when (normalized) {
            "all_apps" -> {
                if (performGlobalAction(GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS)) {
                    return done(true, "Opened app drawer.")
                }
                val home = packageManager.resolveActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
                )
                val pkg = home?.activityInfo?.packageName
                    ?: return done(false, "Could not find the home launcher.")
                try {
                    startActivity(Intent(Intent.ACTION_ALL_APPS).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    done(true, "Opened app drawer.")
                } catch (failure: RuntimeException) {
                    Log.w("Joyride", "Could not open app drawer", failure)
                    done(false, "Android could not open the app drawer.")
                }
            }
            "settings" -> {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    done(true, "Opened Settings.")
                } catch (failure: RuntimeException) {
                    Log.w("Joyride", "Could not open Settings", failure)
                    done(false, "Android could not open Settings.")
                }
            }
            "menu" -> done(false, "Global menu action requires Android 16+ (try tapping the app's menu icon).")
            "media_play_pause" -> {
                val (_, msg) = deviceControl("media_play_pause", null)
                done(true, msg)
            }
            else -> {
                if (dynamicMatch != null) {
                    val ok = performGlobalAction(dynamicMatch.id)
                    done(ok, if (ok) "Performed \"${dynamicMatch.label}\"." else "Android rejected \"${dynamicMatch.label}\".")
                } else {
                    done(false, "Unsupported system action: $normalized.")
                }
            }
        }
    }

    private fun tryRecentsSplitScreen(done: (Boolean, String) -> Unit) {
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) {
            return done(false, "Could not open Recents to start split screen.")
        }
        val splitWords = listOf("split top", "split screen", "open in split", "split view", "split")
        fun findSplitNode(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? =
            nodes.firstOrNull { node ->
                if (!node.isVisibleToUser || node.isPassword) return@firstOrNull false
                val label = listOfNotNull(
                    node.text?.toString(),
                    node.contentDescription?.toString(),
                ).joinToString(" ").lowercase()
                splitWords.any { label.contains(it) }
            }
        fun clickNode(node: AccessibilityNodeInfo): Boolean {
            val clickable = findAncestor(node) { it.isClickable } ?: node
            return clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        fun findRecentsNodes(): List<AccessibilityNodeInfo> {
            val root = windows.firstOrNull { it.isFocused }?.root ?: rootInActiveWindow ?: return emptyList()
            return collectVisibleNodes(root)
        }
        main.postDelayed({
            val nodes = findRecentsNodes()
            val directSplit = findSplitNode(nodes)
            if (directSplit != null && clickNode(directSplit)) {
                return@postDelayed done(true, "Opened Recents and selected Split screen. Choose the second app.")
            }
            // Locate the centered app icon / menu button above the active Recents card.
            val bounds = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
            val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
            val menuBtn = nodes.filter { node ->
                if (!node.isVisibleToUser || node.isPassword) return@filter false
                if (!node.isClickable && findAncestor(node) { it.isClickable } == null) return@filter false
                val res = node.viewIdResourceName?.substringAfter(":id/")?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                val looksLikeTaskMenu = res == "icon" || res.contains("task_icon") || res.contains("app_icon") ||
                    res.contains("menu") || res.contains("options") || desc.contains("app info") ||
                    desc.contains("more options") || desc.contains("menu")
                if (!looksLikeTaskMenu) return@filter false
                node.getBoundsInScreen(rect)
                rect.top in (bounds.height() * 0.05).toInt()..(bounds.height() * 0.45).toInt() &&
                    rect.centerX() in (bounds.width() * 0.25).toInt()..(bounds.width() * 0.75).toInt()
            }.minByOrNull { node ->
                node.getBoundsInScreen(rect)
                kotlin.math.abs(rect.centerX() - bounds.centerX())
            }
            if (menuBtn != null && clickNode(menuBtn)) {
                main.postDelayed({
                    val menuNodes = findRecentsNodes()
                    val splitItem = findSplitNode(menuNodes)
                    if (splitItem != null && clickNode(splitItem)) {
                        done(true, "Opened Recents menu and selected Split screen. Choose the second app.")
                    } else {
                        done(true, "Opened Recents app menu. Inspect the screen with get_screen_elements and tap the Split screen option.")
                    }
                }, 320L)
            } else {
                done(true, "Opened Recents (direct split-screen action is not supported by this launcher). Inspect with get_screen_elements to open the app menu and tap Split screen.")
            }
        }, 450L)
    }

    fun systemGesture(
        gestureName: String,
        normX: Int?,
        normY: Int?,
        normX1: Int?,
        normY1: Int?,
        normX2: Int?,
        normY2: Int?,
        normSpan: Int?,
        durationMs: Long,
        holdMs: Long,
        customPaths: List<List<Int>>?,
        pointCursor: (Float, Float, Long) -> Unit,
        done: (Boolean, String) -> Unit,
    ) {
        val b = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val sw = b.width().coerceAtLeast(1)
        val sh = b.height().coerceAtLeast(1)
        fun px(n: Int) = SkydiveAnnotations.denorm(n, sw).toFloat()
        fun py(n: Int) = SkydiveAnnotations.denorm(n, sh).toFloat()
        val dur = durationMs.coerceIn(100L, 2_000L)
        val hold = holdMs.coerceIn(0L, 1_500L)

        fun dispatchStrokes(strokes: List<GestureDescription.StrokeDescription>, label: String) {
            val builder = GestureDescription.Builder()
            strokes.forEach(builder::addStroke)
            val ok = try {
                dispatchGesture(builder.build(), object : GestureResultCallback() {
                    override fun onCompleted(description: GestureDescription) = done(true, "Performed $label.")
                    override fun onCancelled(description: GestureDescription) = done(false, "Gesture $label was cancelled.")
                }, main)
            } catch (failure: RuntimeException) {
                Log.w("Joyride", "systemGesture $label failed", failure)
                false
            }
            if (!ok) done(false, "Android rejected gesture $label.")
        }

        fun lineStroke(x1: Float, y1: Float, x2: Float, y2: Float, d: Long, startDelay: Long = 0L) =
            GestureDescription.StrokeDescription(
                Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, startDelay, d
            )

        fun holdThenDrag(x1: Float, y1: Float, x2: Float, y2: Float, initialHold: Long, moveDur: Long, label: String) {
            if (initialHold <= 0L) {
                pointCursor(x2, y2, moveDur)
                return dispatchStrokes(listOf(lineStroke(x1, y1, x2, y2, moveDur)), label)
            }
            pointCursor(x1, y1, minOf(initialHold, 240L))
            val first = GestureDescription.StrokeDescription(
                Path().apply { moveTo(x1, y1) }, 0, initialHold, true
            )
            val ok = try {
                dispatchGesture(GestureDescription.Builder().addStroke(first).build(), object : GestureResultCallback() {
                    override fun onCompleted(description: GestureDescription) {
                        pointCursor(x2, y2, moveDur)
                        val move = first.continueStroke(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, 0, moveDur, false)
                        dispatchStrokes(listOf(move), label)
                    }
                    override fun onCancelled(description: GestureDescription) = done(false, "Gesture $label was cancelled.")
                }, main)
            } catch (failure: RuntimeException) {
                Log.w("Joyride", "holdThenDrag $label failed", failure)
                false
            }
            if (!ok) done(false, "Android rejected gesture $label.")
        }

        val name = gestureName.trim().lowercase()
        val cx = px(normX ?: 500)
        val cy = py(normY ?: 500)
        val spanPx = ((normSpan ?: 240).coerceIn(80, 450) / 1000f) * minOf(sw, sh)

        when (name) {
            "edge_back_left" -> {
                val y = py(normY ?: 500)
                val x1 = 4f
                val x2 = (sw * 0.28f).coerceAtLeast(120f)
                pointCursor(x2, y, 200L)
                dispatchStrokes(listOf(lineStroke(x1, y, x2, y, 200L)), name)
            }
            "edge_back_right" -> {
                val y = py(normY ?: 500)
                val x1 = (sw - 4).toFloat()
                val x2 = (sw * 0.72f).coerceAtMost((sw - 120).toFloat())
                pointCursor(x2, y, 200L)
                dispatchStrokes(listOf(lineStroke(x1, y, x2, y, 200L)), name)
            }
            "gesture_home" -> {
                val x = (sw * 0.5f)
                val y1 = (sh - 4).toFloat()
                val y2 = sh * 0.45f
                pointCursor(x, y2, 220L)
                dispatchStrokes(listOf(lineStroke(x, y1, x, y2, 220L)), name)
            }
            "gesture_recents" -> {
                val x = sw * 0.5f
                val y1 = (sh - 4).toFloat()
                val y2 = sh * 0.58f
                pointCursor(x, y2, 250L)
                val first = GestureDescription.StrokeDescription(
                    Path().apply { moveTo(x, y1); lineTo(x, y2) }, 0, 260L, true
                )
                val ok = try {
                    dispatchGesture(GestureDescription.Builder().addStroke(first).build(), object : GestureResultCallback() {
                        override fun onCompleted(description: GestureDescription) {
                            val pause = first.continueStroke(Path().apply { moveTo(x, y2) }, 0, 480L, false)
                            dispatchStrokes(listOf(pause), name)
                        }
                        override fun onCancelled(description: GestureDescription) = done(false, "Gesture $name was cancelled.")
                    }, main)
                } catch (failure: RuntimeException) {
                    false
                }
                if (!ok) done(false, "Android rejected gesture $name.")
            }
            "gesture_switch_app_left" -> {
                val y = (sh - 18).coerceAtLeast(1).toFloat()
                pointCursor(sw * 0.2f, y, 220L)
                dispatchStrokes(listOf(lineStroke(sw * 0.8f, y, sw * 0.2f, y, 220L)), name)
            }
            "gesture_switch_app_right" -> {
                val y = (sh - 18).coerceAtLeast(1).toFloat()
                pointCursor(sw * 0.8f, y, 220L)
                dispatchStrokes(listOf(lineStroke(sw * 0.2f, y, sw * 0.8f, y, 220L)), name)
            }
            "gesture_notifications" -> {
                val x = sw * 0.5f
                pointCursor(x, sh * 0.55f, 260L)
                dispatchStrokes(listOf(lineStroke(x, 4f, x, sh * 0.55f, 260L)), name)
            }
            "gesture_quick_settings" -> {
                pointCursor(sw * 0.5f, sh * 0.55f, 260L)
                dispatchStrokes(listOf(
                    lineStroke(sw * 0.35f, 4f, sw * 0.35f, sh * 0.55f, 260L),
                    lineStroke(sw * 0.65f, 4f, sw * 0.65f, sh * 0.55f, 260L),
                ), name)
            }
            "pinch_in" -> {
                val startOff = spanPx
                val endOff = (spanPx * 0.22f).coerceAtLeast(18f)
                pointCursor(cx, cy, dur.coerceAtMost(240L))
                dispatchStrokes(listOf(
                    lineStroke((cx - startOff).coerceIn(2f, sw - 2f), cy, (cx - endOff).coerceIn(2f, sw - 2f), cy, dur),
                    lineStroke((cx + startOff).coerceIn(2f, sw - 2f), cy, (cx + endOff).coerceIn(2f, sw - 2f), cy, dur),
                ), name)
            }
            "pinch_out" -> {
                val startOff = (spanPx * 0.22f).coerceAtLeast(18f)
                val endOff = spanPx
                pointCursor(cx, cy, dur.coerceAtMost(240L))
                dispatchStrokes(listOf(
                    lineStroke((cx - startOff).coerceIn(2f, sw - 2f), cy, (cx - endOff).coerceIn(2f, sw - 2f), cy, dur),
                    lineStroke((cx + startOff).coerceIn(2f, sw - 2f), cy, (cx + endOff).coerceIn(2f, sw - 2f), cy, dur),
                ), name)
            }
            "two_finger_swipe" -> {
                if (normX1 == null || normY1 == null || normX2 == null || normY2 == null) {
                    return done(false, "Provide x1, y1, x2, y2 (0-1000) for two_finger_swipe.")
                }
                val off = (sw * 0.08f).coerceAtLeast(40f)
                val vertical = kotlin.math.abs(normY2 - normY1) >= kotlin.math.abs(normX2 - normX1)
                val dx = if (vertical) off else 0f
                val dy = if (vertical) 0f else off
                pointCursor(px(normX2), py(normY2), dur.coerceAtMost(240L))
                dispatchStrokes(listOf(
                    lineStroke((px(normX1) - dx).coerceIn(2f, sw - 2f), (py(normY1) - dy).coerceIn(2f, sh - 2f),
                        (px(normX2) - dx).coerceIn(2f, sw - 2f), (py(normY2) - dy).coerceIn(2f, sh - 2f), dur),
                    lineStroke((px(normX1) + dx).coerceIn(2f, sw - 2f), (py(normY1) + dy).coerceIn(2f, sh - 2f),
                        (px(normX2) + dx).coerceIn(2f, sw - 2f), (py(normY2) + dy).coerceIn(2f, sh - 2f), dur),
                ), name)
            }
            "three_finger_swipe_down", "three_finger_swipe_up", "three_finger_swipe_left", "three_finger_swipe_right" -> {
                val xs = listOf(sw * 0.25f, sw * 0.5f, sw * 0.75f)
                val ys = listOf(sh * 0.35f, sh * 0.5f, sh * 0.65f)
                val strokes = when (name) {
                    "three_finger_swipe_down" -> xs.map { lineStroke(it, sh * 0.28f, it, sh * 0.72f, dur) }
                    "three_finger_swipe_up" -> xs.map { lineStroke(it, sh * 0.72f, it, sh * 0.28f, dur) }
                    "three_finger_swipe_left" -> ys.map { lineStroke(sw * 0.78f, it, sw * 0.22f, it, dur) }
                    else -> ys.map { lineStroke(sw * 0.22f, it, sw * 0.78f, it, dur) }
                }
                pointCursor(sw * 0.5f, sh * 0.5f, dur.coerceAtMost(240L))
                dispatchStrokes(strokes, name)
            }
            "hold_and_drag" -> {
                if (normX1 == null || normY1 == null || normX2 == null || normY2 == null) {
                    return done(false, "Provide x1, y1, x2, y2 (0-1000) for hold_and_drag.")
                }
                holdThenDrag(px(normX1), py(normY1), px(normX2), py(normY2), hold.coerceAtLeast(500L), dur, name)
            }
            "custom_gesture" -> {
                if (customPaths.isNullOrEmpty() || customPaths.size > 3) {
                    return done(false, "Provide 1 to 3 finger paths in paths [[x1,y1,x2,y2,...]].")
                }
                val strokes = customPaths.map { pts ->
                    if (pts.size < 4 || pts.size % 2 != 0 || pts.size > 64) {
                        return done(false, "Each path needs 2 to 32 (x,y) normalized points.")
                    }
                    val p = Path().apply {
                        moveTo(px(pts[0]), py(pts[1]))
                        for (i in 2 until pts.size step 2) lineTo(px(pts[i]), py(pts[i + 1]))
                    }
                    GestureDescription.StrokeDescription(p, 0, dur)
                }
                pointCursor(px(customPaths.first()[0]), py(customPaths.first()[1]), 160L)
                dispatchStrokes(strokes, name)
            }
            else -> done(false, "Unsupported system gesture: $name.")
        }
    }

    fun screenElements(): JSONObject {
        val out = JSONObject()
        val elements = JSONArray()
        if (instance !== this || getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked ||
            !getSystemService(PowerManager::class.java)!!.isInteractive) {
            return out.put("error", "Screen is locked or unavailable.").put("elements", elements)
        }
        val focused = windows.firstOrNull { it.isFocused }
            ?: return out.put("error", "No focused window.").put("elements", elements)
        if (focused.displayId != 0) {
            return out.put("error", "Unsupported display.").put("elements", elements)
        }
        val root = focused.root
            ?: return out.put("error", "No accessibility tree exposed for this window.").put("elements", elements)
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName) {
            return out.put("error", "This screen cannot be inspected.").put("elements", elements)
        }
        protectedDialogReason(focused.type, pkg, root)?.let { reason ->
            return out.put("error", reason).put("protected", true).put("elements", elements)
        }
        val screenBounds = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val sw = screenBounds.width().coerceAtLeast(1)
        val sh = screenBounds.height().coerceAtLeast(1)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
        val cached = ArrayList<CachedElement>()
        val barCandidates = ArrayList<SkydiveUiHelpers.BarCandidate>()
        val editableIds = ArrayList<Int>()
        val scrollableIds = ArrayList<Int>()
        val actionBarButtons = JSONArray()
        var selectedCount = 0
        var checkedCount = 0
        var checkableCount = 0
        var longClickableCount = 0
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TREE_NODES && elements.length() < MAX_ELEMENTS) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (depth > MAX_TREE_DEPTH || !node.isVisibleToUser) continue
            val sensitive = node.isPassword || SkydiveEditor.sensitive(node.inputType)
            node.getBoundsInScreen(rect)
            val validBounds = rect.width() > 0 && rect.height() > 0 && rect.intersects(0, 0, sw, sh)
            val text = if (sensitive) "" else node.text?.toString()?.trim().orEmpty().take(MAX_LABEL_LEN)
            val desc = if (sensitive) "" else node.contentDescription?.toString()?.trim().orEmpty().take(MAX_LABEL_LEN)
            val hint = if (sensitive) "" else node.hintText?.toString()?.trim().orEmpty().take(MAX_LABEL_LEN)
            val stateDesc = if (sensitive) "" else node.stateDescription?.toString()?.trim().orEmpty().take(48)
            val resId = node.viewIdResourceName?.substringAfter(":id/").orEmpty()
            val customActions = if (sensitive) emptyList() else SkydiveUiHelpers.filterCustomActionLabels(
                node.actionList.map { it.label?.toString() }
            )
            val interactive = node.isClickable || node.isLongClickable || node.isEditable ||
                node.isScrollable || node.isCheckable || customActions.isNotEmpty()
            if (validBounds && (interactive || text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() || stateDesc.isNotEmpty())) {
                val left = rect.left.coerceIn(0, sw - 1)
                val top = rect.top.coerceIn(0, sh - 1)
                val right = rect.right.coerceIn(left + 1, sw)
                val bottom = rect.bottom.coerceIn(top + 1, sh)
                val denomX = (sw - 1).coerceAtLeast(1)
                val denomY = (sh - 1).coerceAtLeast(1)
                val normL = (left * 1000.0 / denomX).toInt().coerceIn(0, 1000)
                val normT = (top * 1000.0 / denomY).toInt().coerceIn(0, 1000)
                val normR = (right * 1000.0 / denomX).toInt().coerceIn(0, 1000)
                val normB = (bottom * 1000.0 / denomY).toInt().coerceIn(0, 1000)
                val normX = (((left + right) / 2.0) * 1000.0 / denomX).toInt().coerceIn(0, 1000)
                val normY = (((top + bottom) / 2.0) * 1000.0 / denomY).toInt().coerceIn(0, 1000)
                val id = cached.size
                cached.add(CachedElement(
                    id = id,
                    pkg = pkg,
                    text = text,
                    desc = desc,
                    hint = hint,
                    bounds = Rect(left, top, right, bottom),
                    clickable = node.isClickable,
                    editable = node.isEditable,
                ))
                val region = SkydiveUiHelpers.regionName(normX, normY)
                val contextLabel = findContextLabel(node, text, desc)
                val item = JSONObject().put("id", id).put("x", normX).put("y", normY)
                    .put("bounds", JSONArray(listOf(normL, normT, normR, normB)))
                    .put("region", region)
                if (text.isNotEmpty()) item.put("text", text)
                if (desc.isNotEmpty()) item.put("desc", desc)
                if (hint.isNotEmpty()) item.put("hint", hint)
                if (stateDesc.isNotEmpty()) item.put("state", stateDesc)
                if (contextLabel.isNotEmpty()) item.put("context", contextLabel)
                if (resId.isNotEmpty()) item.put("res", resId)
                val cls = node.className?.toString()?.substringAfterLast('.').orEmpty()
                if (cls.isNotEmpty()) item.put("type", cls)
                if (node.isHeading) item.put("heading", true)
                if (!node.isEnabled) item.put("disabled", true)
                if (node.isClickable) item.put("clickable", true)
                if (node.isLongClickable) {
                    item.put("long_clickable", true)
                    longClickableCount++
                }
                if (node.isEditable) {
                    item.put("editable", true)
                    if (editableIds.size < 8) editableIds.add(id)
                }
                if (node.isScrollable) {
                    item.put("scrollable", true)
                    if (scrollableIds.size < 8) scrollableIds.add(id)
                }
                if (node.isCheckable) {
                    checkableCount++
                    val checked = if (Build.VERSION.SDK_INT >= 36)
                        node.checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
                    else @Suppress("DEPRECATION") node.isChecked
                    if (checked) checkedCount++
                    item.put("checked", checked)
                }
                if (node.isSelected) {
                    item.put("selected", true)
                    // Exclude navigation tabs/pills in top or bottom chrome from multi-select counting.
                    val isNavChrome = normY < 150 || normY > 870 ||
                        cls.contains("Tab", ignoreCase = true) ||
                        resId.contains("tab", ignoreCase = true) ||
                        resId.contains("navigation", ignoreCase = true) ||
                        resId.contains("bottom_bar", ignoreCase = true)
                    if (!isNavChrome) selectedCount++
                }
                if (node.isFocused) item.put("focused", true)
                if (sensitive) item.put("sensitive", true)
                if (customActions.isNotEmpty()) item.put("custom_actions", JSONArray(customActions))
                val barLabel = text.ifEmpty { desc }
                if (barLabel.isNotEmpty() && (normY <= 180 || normY >= 860)) {
                    barCandidates.add(SkydiveUiHelpers.BarCandidate(barLabel, normY, node.isClickable))
                    if (node.isClickable && actionBarButtons.length() < 12) {
                        actionBarButtons.put(JSONObject().put("id", id).put("label", barLabel.take(40)).put("region", region))
                    }
                }
                elements.put(item)
            }
            if (depth < MAX_TREE_DEPTH) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to (depth + 1)) }
                }
            }
        }
        val truncated = queue.isNotEmpty()
        val selection = SkydiveUiHelpers.detectSelectionMode(barCandidates, selectedCount, checkedCount, checkableCount)
        val summary = JSONObject()
            .put("element_count", elements.length())
            .put("visited_nodes", visited)
            .put("truncated", truncated)
            .put("selection_mode", selection.active)
            .put("selected_count", selection.reportedCount)
            .put("checkable_count", checkableCount)
            .put("checked_count", checkedCount)
            .put("long_clickable_count", longClickableCount)
        if (editableIds.isNotEmpty()) summary.put("editable_ids", JSONArray(editableIds))
        if (scrollableIds.isNotEmpty()) summary.put("scrollable_ids", JSONArray(scrollableIds))
        if (selection.active && actionBarButtons.length() > 0) summary.put("action_bar_controls", actionBarButtons)
        val hint = when {
            selection.active -> "Selection mode is active (${selection.reportedCount} selected). Batch-select all remaining targets in one turn BEFORE tapping the shared toolbar action once."
            longClickableCount >= 2 || checkableCount >= 2 -> "Multiple selectable/long-clickable items are visible. For bulk requests on 2+ items, select the first item once, verify selection_mode, batch-select the rest, then apply the shared action once."
            truncated -> "Tree was truncated at $visited nodes; scroll if the target item is not visible."
            else -> ""
        }
        if (hint.isNotEmpty()) summary.put("hint", hint)
        // Mark duplicate visible labels so the model immediately uses context/region/element_id.
        val labelCounts = HashMap<String, Int>()
        for (i in 0 until elements.length()) {
            val obj = elements.optJSONObject(i) ?: continue
            val key = (obj.optString("text").ifEmpty { obj.optString("desc") }).trim().lowercase()
            if (key.isNotEmpty()) labelCounts[key] = (labelCounts[key] ?: 0) + 1
        }
        for (i in 0 until elements.length()) {
            val obj = elements.optJSONObject(i) ?: continue
            val key = (obj.optString("text").ifEmpty { obj.optString("desc") }).trim().lowercase()
            if (key.isNotEmpty() && (labelCounts[key] ?: 0) > 1) {
                obj.put("duplicate", true)
            }
        }
        lastElementsPkg = pkg
        lastElements = cached
        var customCount = 0
        var dupeCount = 0
        for (i in 0 until elements.length()) {
            val obj = elements.optJSONObject(i) ?: continue
            if (obj.has("custom_actions")) customCount++
            if (obj.optBoolean("duplicate")) dupeCount++
        }
        JoyrideLog.i(
            "ui.scan",
            "pkg=$pkg ms=${SystemClock.elapsedRealtime() - scanStartedAt} visited=$visited elements=${elements.length()} truncated=$truncated selMode=${selection.active} selected=${selection.reportedCount} longClick=$longClickableCount checkable=$checkableCount custom=$customCount dupes=$dupeCount",
        )
        return out.put("package", pkg).put("summary", summary).put("elements", elements)
    }

    private fun findContextLabel(node: AccessibilityNodeInfo, ownText: String, ownDesc: String): String {
        val ownLower = setOf(ownText.lowercase(), ownDesc.lowercase()).filter { it.isNotEmpty() }.toSet()
        var current: AccessibilityNodeInfo? = node.parent
        var hops = 0
        while (current != null && hops < 3) {
            val childCount = minOf(current.childCount, 8)
            for (i in 0 until childCount) {
                val sibling = current.getChild(i) ?: continue
                if (sibling == node || sibling.isPassword || !sibling.isVisibleToUser) continue
                val t = sibling.text?.toString()?.trim().orEmpty()
                val d = sibling.contentDescription?.toString()?.trim().orEmpty()
                val pick = t.ifEmpty { d }
                if (pick.isNotEmpty() && pick.lowercase() !in ownLower) {
                    return pick.take(60)
                }
            }
            current = current.parent
            hops++
        }
        return ""
    }

    private fun focusedInspectableRoot(): Pair<String, AccessibilityNodeInfo>? {
        if (instance !== this || getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked ||
            !getSystemService(PowerManager::class.java)!!.isInteractive) return null
        val focused = windows.firstOrNull { it.isFocused } ?: return null
        if (focused.displayId != 0) return null
        val root = focused.root ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName || !navigationAllowed(focused.type, pkg, root)) return null
        return pkg to root
    }

    private fun collectVisibleNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TREE_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (depth > MAX_TREE_DEPTH || !node.isVisibleToUser) continue
            result.add(node)
            if (depth < MAX_TREE_DEPTH) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to (depth + 1)) }
                }
            }
        }
        return result
    }

    private fun findAncestor(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 6) {
            if (predicate(current)) return current
            current = current.parent
            hops++
        }
        return null
    }

    private sealed class TargetMatch {
        data class Unique(val node: AccessibilityNodeInfo) : TargetMatch()
        data class Ambiguous(val candidates: List<Map<String, Any>>) : TargetMatch()
        data object NotFound : TargetMatch()
    }

    private fun describeCandidate(pkg: String, node: AccessibilityNodeInfo, index: Int): Map<String, Any> {
        val bounds = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val sw = bounds.width().coerceAtLeast(1)
        val sh = bounds.height().coerceAtLeast(1)
        val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val normX = ((rect.exactCenterX() * 1000f) / (sw - 1).coerceAtLeast(1)).toInt().coerceIn(0, 1000)
        val normY = ((rect.exactCenterY() * 1000f) / (sh - 1).coerceAtLeast(1)).toInt().coerceIn(0, 1000)
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val label = text.ifEmpty { desc }.ifEmpty { node.hintText?.toString()?.trim().orEmpty() }
        val context = findContextLabel(node, text, desc)
        val cachedId = if (lastElementsPkg == pkg) {
            lastElements.firstOrNull { it.bounds == rect }?.id
        } else null
        val map = mutableMapOf<String, Any>(
            "label" to label.ifEmpty { "item $index" },
            "region" to SkydiveUiHelpers.regionName(normX, normY),
            "x" to normX,
            "y" to normY,
        )
        if (cachedId != null) map["id"] = cachedId
        if (context.isNotEmpty()) map["context"] = context
        return map
    }

    private fun resolveTargetMatch(
        pkg: String,
        nodes: List<AccessibilityNodeInfo>,
        elementId: Int?,
        query: String?,
    ): TargetMatch {
        val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
        val trimmedQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        if (elementId != null) {
            if (lastElementsPkg != pkg) return TargetMatch.NotFound
            val cached = lastElements.firstOrNull { it.id == elementId } ?: return TargetMatch.NotFound
            val exact = nodes.firstOrNull { node ->
                node.getBoundsInScreen(rect)
                rect == cached.bounds &&
                    (node.isPassword || node.text?.toString()?.trim().orEmpty() == cached.text)
            }
            if (exact != null) return TargetMatch.Unique(exact)
            val fallbackHits = nodes.filter { node ->
                val t = node.text?.toString()?.trim().orEmpty()
                val d = node.contentDescription?.toString()?.trim().orEmpty()
                (cached.text.isNotEmpty() && t == cached.text) ||
                    (cached.desc.isNotEmpty() && d == cached.desc)
            }
            return if (fallbackHits.size == 1) TargetMatch.Unique(fallbackHits.single()) else TargetMatch.NotFound
        }
        if (trimmedQuery == null) return TargetMatch.NotFound
        val lower = trimmedQuery.lowercase()
        fun distinctMatches(predicate: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
            val hits = nodes.filter { !it.isPassword && predicate(it) }
                .sortedByDescending { it.isClickable || it.isLongClickable || it.isEditable }
            val chosen = ArrayList<AccessibilityNodeInfo>()
            val chosenBounds = ArrayList<Rect>()
            for (hit in hits) {
                hit.getBoundsInScreen(rect)
                if (rect.width() <= 0 || rect.height() <= 0) continue
                val overlaps = chosenBounds.any {
                    SkydiveUiHelpers.heavilyOverlaps(it.left, it.top, it.right, it.bottom, rect.left, rect.top, rect.right, rect.bottom)
                }
                if (!overlaps) {
                    chosen.add(hit)
                    chosenBounds.add(Rect(rect))
                }
            }
            return chosen
        }
        val hits = distinctMatches {
            it.text?.toString()?.trim().equals(trimmedQuery, ignoreCase = true) ||
                it.contentDescription?.toString()?.trim().equals(trimmedQuery, ignoreCase = true) ||
                it.hintText?.toString()?.trim().equals(trimmedQuery, ignoreCase = true) ||
                it.viewIdResourceName?.substringAfter(":id/").equals(trimmedQuery, ignoreCase = true)
        }.ifEmpty {
            distinctMatches {
                it.text?.toString()?.trim()?.lowercase()?.startsWith(lower) == true ||
                    it.contentDescription?.toString()?.trim()?.lowercase()?.startsWith(lower) == true
            }
        }.ifEmpty {
            distinctMatches {
                it.text?.toString()?.trim()?.lowercase()?.contains(lower) == true ||
                    it.contentDescription?.toString()?.trim()?.lowercase()?.contains(lower) == true ||
                    it.hintText?.toString()?.trim()?.lowercase()?.contains(lower) == true ||
                    it.viewIdResourceName?.substringAfter(":id/")?.lowercase()?.contains(lower) == true
            }
        }
        return when {
            hits.isEmpty() -> {
                JoyrideLog.d("ui.match", "mode=query result=not_found qLen=${trimmedQuery.length} pkg=$pkg")
                TargetMatch.NotFound
            }
            hits.size == 1 -> {
                JoyrideLog.d("ui.match", "mode=query result=unique pkg=$pkg")
                TargetMatch.Unique(hits.single())
            }
            else -> {
                val cands = hits.take(6).mapIndexed { i, n -> describeCandidate(pkg, n, i + 1) }
                JoyrideLog.i("ui.match", "mode=query result=ambiguous candidates=${cands.size} pkg=$pkg")
                TargetMatch.Ambiguous(cands)
            }
        }
    }

    private fun resolveTargetNode(
        pkg: String,
        nodes: List<AccessibilityNodeInfo>,
        elementId: Int?,
        query: String?,
    ): AccessibilityNodeInfo? = when (val match = resolveTargetMatch(pkg, nodes, elementId, query)) {
        is TargetMatch.Unique -> match.node
        else -> null
    }

    private fun dispatchTapGesture(cx: Float, cy: Float, durationMs: Long, done: (Boolean) -> Unit) {
        val screenBounds = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        if (!screenBounds.contains(cx.toInt(), cy.toInt())) return done(false)
        val path = Path().apply { moveTo(cx, cy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
        val accepted = try {
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(description: GestureDescription) = done(true)
                override fun onCancelled(description: GestureDescription) = done(false)
            }, main)
        } catch (failure: RuntimeException) {
            Log.w("Joyride", "Gesture dispatch failed", failure)
            false
        }
        if (!accepted) done(false)
    }

    fun longPress(
        elementId: Int?,
        query: String?,
        normX: Int?,
        normY: Int?,
        durationMs: Long,
        pointCursor: (Float, Float, Long) -> Unit,
        done: (Boolean, String, List<Map<String, Any>>?) -> Unit,
    ) {
        val holdMs = durationMs.coerceIn(600L, 2_500L)
        val inspected = focusedInspectableRoot()
        val screenBounds = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
        if (inspected != null && (elementId != null || !query.isNullOrBlank())) {
            val (pkg, root) = inspected
            val nodes = collectVisibleNodes(root)
            when (val match = resolveTargetMatch(pkg, nodes, elementId, query)) {
                is TargetMatch.Unique -> {
                    val targetNode = match.node
                    targetNode.getBoundsInScreen(rect)
                    val cx = rect.exactCenterX()
                    val cy = rect.exactCenterY()
                    val label = targetNode.text?.toString()?.trim().orEmpty()
                        .ifEmpty { targetNode.contentDescription?.toString()?.trim().orEmpty() }
                        .ifEmpty { query?.trim() ?: "element #$elementId" }
                    pointCursor(cx, cy, holdMs)
                    val longClickable = findAncestor(targetNode) { it.isLongClickable }
                    if (longClickable != null && longClickable.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                        return done(true, "Long-pressed \"$label\".", null)
                    }
                    return dispatchTapGesture(cx, cy, holdMs) { ok ->
                        done(ok, if (ok) "Long-pressed \"$label\" (${holdMs}ms)." else "Long-press on \"$label\" failed.", null)
                    }
                }
                is TargetMatch.Ambiguous -> {
                    return done(
                        false,
                        "Multiple elements matched \"${query?.trim()}\". Call get_screen_elements and choose the exact element_id using region/context (or ask the user).",
                        match.candidates,
                    )
                }
                TargetMatch.NotFound -> Unit
            }
            if (elementId != null && lastElementsPkg == pkg) {
                val cached = lastElements.firstOrNull { it.id == elementId }
                if (cached != null) {
                    val cx = cached.bounds.exactCenterX()
                    val cy = cached.bounds.exactCenterY()
                    pointCursor(cx, cy, holdMs)
                    return dispatchTapGesture(cx, cy, holdMs) { ok ->
                        done(ok, if (ok) "Long-pressed element #$elementId (${holdMs}ms)." else "Long-press on element #$elementId failed.", null)
                    }
                }
            }
            return done(false, "Element not found on screen. Call get_screen_elements to refresh.", null)
        }
        if (normX != null && normY != null && normX in 0..1000 && normY in 0..1000) {
            val cx = (normX.toLong() * (screenBounds.width() - 1).coerceAtLeast(1) / 1000L).toFloat()
            val cy = (normY.toLong() * (screenBounds.height() - 1).coerceAtLeast(1) / 1000L).toFloat()
            pointCursor(cx, cy, holdMs)
            return dispatchTapGesture(cx, cy, holdMs) { ok ->
                done(ok, if (ok) "Long-pressed ($normX,$normY) for ${holdMs}ms." else "Long-press failed.", null)
            }
        }
        done(false, "Provide element_id, query, or normalized (x, y) coordinates.", null)
    }

    fun doubleTap(
        elementId: Int?,
        query: String?,
        normX: Int?,
        normY: Int?,
        pointCursor: (Float, Float) -> Unit,
        done: (Boolean, String, List<Map<String, Any>>?) -> Unit,
    ) {
        val screenBounds = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
        val coords: Pair<Float, Float> = when {
            elementId != null || !query.isNullOrBlank() -> {
                val (pkg, root) = focusedInspectableRoot()
                    ?: return done(false, "No accessible screen available.", null)
                when (val match = resolveTargetMatch(pkg, collectVisibleNodes(root), elementId, query)) {
                    is TargetMatch.Unique -> {
                        match.node.getBoundsInScreen(rect)
                        rect.exactCenterX() to rect.exactCenterY()
                    }
                    is TargetMatch.Ambiguous -> return done(
                        false,
                        "Multiple elements matched \"${query?.trim()}\". Choose the exact element_id using region/context (or ask the user).",
                        match.candidates,
                    )
                    TargetMatch.NotFound -> {
                        if (elementId != null && lastElementsPkg == pkg) {
                            val cached = lastElements.firstOrNull { it.id == elementId }
                                ?: return done(false, "Element #$elementId not found.", null)
                            cached.bounds.exactCenterX() to cached.bounds.exactCenterY()
                        } else return done(false, "Element not found on screen.", null)
                    }
                }
            }
            normX != null && normY != null && normX in 0..1000 && normY in 0..1000 -> {
                (normX.toLong() * (screenBounds.width() - 1).coerceAtLeast(1) / 1000L).toFloat() to
                    (normY.toLong() * (screenBounds.height() - 1).coerceAtLeast(1) / 1000L).toFloat()
            }
            else -> return done(false, "Provide element_id, query, or normalized (x, y) coordinates.", null)
        }
        val (cx, cy) = coords
        if (!screenBounds.contains(cx.toInt(), cy.toInt())) return done(false, "Target is off screen.", null)
        pointCursor(cx, cy)
        val path1 = Path().apply { moveTo(cx, cy) }
        val path2 = Path().apply { moveTo(cx, cy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path1, 0, 40))
            .addStroke(GestureDescription.StrokeDescription(path2, 120, 40))
            .build()
        val accepted = try {
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(description: GestureDescription) = done(true, "Double-tapped target.", null)
                override fun onCancelled(description: GestureDescription) = done(false, "Double-tap was cancelled.", null)
            }, main)
        } catch (failure: RuntimeException) {
            Log.w("Joyride", "doubleTap failed", failure)
            false
        }
        if (!accepted) done(false, "Could not double-tap target.", null)
    }

    fun clickElement(
        elementId: Int?,
        query: String?,
        pointCursor: (Float, Float) -> Unit,
        done: (Boolean, String, List<Map<String, Any>>?) -> Unit,
        actionLabel: String? = null,
    ) {
        val (pkg, root) = focusedInspectableRoot()
            ?: return done(false, "No accessible screen available to click.", null)
        val nodes = collectVisibleNodes(root)
        val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
        val trimmedQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        val wantedAction = actionLabel?.trim()?.takeIf { it.isNotEmpty() }
        when (val match = resolveTargetMatch(pkg, nodes, elementId, query)) {
            is TargetMatch.Unique -> {
                val targetNode = match.node
                targetNode.getBoundsInScreen(rect)
                val cx = rect.exactCenterX()
                val cy = rect.exactCenterY()
                val label = targetNode.text?.toString()?.trim().orEmpty()
                    .ifEmpty { targetNode.contentDescription?.toString()?.trim().orEmpty() }
                    .ifEmpty { trimmedQuery ?: "element #$elementId" }
                pointCursor(cx, cy)
                if (wantedAction != null) {
                    var current: AccessibilityNodeInfo? = targetNode
                    var hops = 0
                    while (current != null && hops < 5) {
                        val action = current.actionList.firstOrNull {
                            it.label?.toString()?.trim()?.equals(wantedAction, ignoreCase = true) == true
                        } ?: current.actionList.firstOrNull {
                            it.label?.toString()?.trim()?.contains(wantedAction, ignoreCase = true) == true
                        }
                        if (action != null && current.performAction(action.id)) {
                            return done(true, "Performed action \"${action.label}\" on \"$label\".", null)
                        }
                        current = current.parent
                        hops++
                    }
                    return done(false, "Action \"$wantedAction\" was not available on \"$label\".", null)
                }
                val clickable = findAncestor(targetNode) { it.isClickable }
                if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return done(true, "Clicked \"$label\".", null)
                }
                return dispatchTapGesture(cx, cy, 50L) { ok ->
                    done(ok, if (ok) "Tapped \"$label\"." else "Could not click \"$label\".", null)
                }
            }
            is TargetMatch.Ambiguous -> {
                return done(
                    false,
                    "Multiple elements matched \"$trimmedQuery\". Do NOT guess — choose the exact element_id using region/context (or ask the user).",
                    match.candidates,
                )
            }
            TargetMatch.NotFound -> Unit
        }

        if (elementId != null && lastElementsPkg == pkg) {
            val cached = lastElements.firstOrNull { it.id == elementId }
            if (cached != null) {
                val cx = cached.bounds.exactCenterX()
                val cy = cached.bounds.exactCenterY()
                pointCursor(cx, cy)
                return dispatchTapGesture(cx, cy, 50L) { ok ->
                    done(ok, if (ok) "Tapped element #$elementId." else "Could not tap element #$elementId.", null)
                }
            }
        }
        done(false, "Element not found on the current screen. Call get_screen_elements to refresh.", null)
    }

    private fun findSubmitButton(
        nodes: List<AccessibilityNodeInfo>,
        fieldBounds: Rect,
    ): AccessibilityNodeInfo? {
        val sendResNames = setOf(
            "send", "send_btn", "btn_send", "send_button", "ib_send", "iv_send",
            "action_send", "msg_send", "message_send", "chat_send", "composer_send",
            "button_send", "send_msg", "submit", "submit_btn", "btn_submit",
            "search_go_btn", "send_icon", "send_message",
        )
        val exactLabels = setOf(
            "send", "send message", "send sms", "send reply", "submit", "post", "search",
        )
        val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
        val candidates = nodes.mapNotNull { node ->
            if (node.isPassword || !node.isEnabled || !node.isVisibleToUser) return@mapNotNull null
            if (!node.isClickable && findAncestor(node) { it.isClickable } == null) return@mapNotNull null
            val res = node.viewIdResourceName?.substringAfter(":id/")?.lowercase().orEmpty()
            val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val resMatch = !res.contains("resend") && (
            res in sendResNames || res.endsWith("_send") || res.endsWith("_send_btn") ||
                res.endsWith("_send_button") || res.endsWith("_send_button_container") ||
                res.contains("send_btn") || res.contains("send_button")
        )
            val labelMatch = desc in exactLabels || text in exactLabels
            if (!resMatch && !labelMatch) return@mapNotNull null
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) return@mapNotNull null
            if (rect == fieldBounds) return@mapNotNull null
            // Prefer send buttons vertically aligned near the text box (and prefer right side).
            val dy = kotlin.math.abs(rect.exactCenterY() - fieldBounds.exactCenterY())
            val sameRowBonus = if (dy <= fieldBounds.height().coerceAtLeast(60) * 1.5f) 0f else 1000f
            val score = sameRowBonus + dy - (if (resMatch) 40f else 0f) - (if (rect.left >= fieldBounds.left) 20f else 0f)
            Triple(node, Rect(rect), score)
        }
        return candidates.minByOrNull { it.third }?.first
    }

    fun setText(
        text: String,
        target: String?,
        elementId: Int?,
        append: Boolean,
        submit: Boolean,
        pointCursor: (Float, Float) -> Unit,
        done: (Boolean, String) -> Unit,
    ) {
        if (text.length > 8192) return done(false, "Text is too long.")
        val (pkg, root) = focusedInspectableRoot()
            ?: return done(false, "No accessible screen available for text input.")
        val nodes = collectVisibleNodes(root)
        val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
        val editableNodes = nodes.filter { it.isEditable && !it.isPassword && !SkydiveEditor.sensitive(it.inputType) }
        val trimmedTarget = target?.trim()?.takeIf { it.isNotEmpty() }
        val node = when {
            elementId != null && lastElementsPkg == pkg -> {
                val cached = lastElements.firstOrNull { it.id == elementId && it.editable }
                if (cached != null) editableNodes.firstOrNull {
                    it.getBoundsInScreen(rect); rect == cached.bounds
                } else null
            }
            trimmedTarget != null -> {
                val lower = trimmedTarget.lowercase()
                editableNodes.firstOrNull {
                    it.hintText?.toString()?.lowercase()?.contains(lower) == true ||
                        it.contentDescription?.toString()?.lowercase()?.contains(lower) == true ||
                        it.text?.toString()?.lowercase()?.contains(lower) == true ||
                        it.viewIdResourceName?.substringAfter(":id/")?.lowercase()?.contains(lower) == true
                }
            }
            else -> root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.takeIf { it.isEditable && !it.isPassword && !SkydiveEditor.sensitive(it.inputType) }
                ?: editableNodes.firstOrNull()
        } ?: return done(false, "No non-sensitive editable text field found on screen.")

        if (node.isPassword || SkydiveEditor.sensitive(node.inputType)) {
            return done(false, "Refusing to enter text into a sensitive or password field.")
        }
        val isMultiLine = (node.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        node.getBoundsInScreen(rect)
        val fieldBounds = Rect(rect)
        pointCursor(fieldBounds.exactCenterX(), fieldBounds.exactCenterY())
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val finalValue = if (append) node.text?.toString().orEmpty() + text else text
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalValue)
        }
        val setOk = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!setOk) return done(false, "Android rejected setting text in that field.")
        if (!submit) return done(true, "Entered text.")

        // Re-scan after text entry because apps often reveal or enable the action button only when non-empty.
        main.postDelayed({
            val freshRoot = focusedInspectableRoot()?.second
            val freshNodes = freshRoot?.let(::collectVisibleNodes).orEmpty()
            val sendBtn = if (freshNodes.isNotEmpty()) findSubmitButton(freshNodes, fieldBounds) else null
            if (sendBtn != null) {
                val sendRect = Rect()
                sendBtn.getBoundsInScreen(sendRect)
                val label = sendBtn.text?.toString()?.trim().orEmpty()
                    .ifEmpty { sendBtn.contentDescription?.toString()?.trim().orEmpty() }
                    .ifEmpty { "Send" }
                pointCursor(sendRect.exactCenterX(), sendRect.exactCenterY())
                val clickable = findAncestor(sendBtn) { it.isClickable } ?: sendBtn
                if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return@postDelayed done(true, "Entered text and clicked \"$label\".")
                }
                return@postDelayed dispatchTapGesture(sendRect.exactCenterX(), sendRect.exactCenterY(), 50L) { ok ->
                    done(ok, if (ok) "Entered text and tapped \"$label\"." else "Entered text, but clicking \"$label\" failed.")
                }
            }
            if (isMultiLine) {
                // Never press Enter blindly on multi-line fields because Enter often inserts a newline instead of submitting.
                return@postDelayed done(
                    true,
                    "Entered text. No explicit action button was found and this field is multi-line, so Enter was NOT pressed. Inspect the screen and activate the intended button if needed."
                )
            }
            val freshRect = Rect()
            val freshEditable = freshNodes.firstOrNull { candidate ->
                candidate.isEditable && !candidate.isPassword && !SkydiveEditor.sensitive(candidate.inputType) &&
                    run { candidate.getBoundsInScreen(freshRect); freshRect == fieldBounds }
            } ?: freshRoot?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.takeIf { it.isEditable && !it.isPassword && !SkydiveEditor.sensitive(it.inputType) }
                ?: node
            val imeOk = freshEditable.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            done(true, if (imeOk) "Entered text and submitted." else "Entered text, but no Send button or IME submit action was available.")
        }, 120L)
    }

    fun resolveElementRect(
        elementId: Int?,
        query: String?,
        normBounds: List<Int>?,
        normPoint: Pair<Int, Int>?,
    ): Pair<Rect?, Pair<Int, Int>?> {
        val screenBounds = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val sw = screenBounds.width().coerceAtLeast(1)
        val sh = screenBounds.height().coerceAtLeast(1)
        if (elementId != null || !query.isNullOrBlank()) {
            val inspected = focusedInspectableRoot()
            val scanStartedAt = SystemClock.elapsedRealtime()
        val rect = Rect()
            if (inspected != null) {
                val (pkg, root) = inspected
                val nodes = collectVisibleNodes(root)
                val targetNode = resolveTargetNode(pkg, nodes, elementId, query)
                if (targetNode != null) {
                    targetNode.getBoundsInScreen(rect)
                    if (rect.width() > 0 && rect.height() > 0) {
                        val safe = Rect(
                            rect.left.coerceIn(0, sw - 1),
                            rect.top.coerceIn(0, sh - 1),
                            rect.right.coerceIn(1, sw),
                            rect.bottom.coerceIn(1, sh),
                        )
                        return safe to (safe.centerX() to safe.centerY())
                    }
                }
                if (elementId != null && lastElementsPkg == pkg) {
                    val cached = lastElements.firstOrNull { it.id == elementId }
                    if (cached != null) return Rect(cached.bounds) to (cached.bounds.centerX() to cached.bounds.centerY())
                }
            }
            return null to null
        }
        if (normBounds != null && normBounds.size == 4) {
            val l = SkydiveAnnotations.denorm(normBounds[0], sw)
            val t = SkydiveAnnotations.denorm(normBounds[1], sh)
            val r = SkydiveAnnotations.denorm(normBounds[2], sw).coerceAtLeast((l + 1).coerceAtMost(sw - 1))
            val b = SkydiveAnnotations.denorm(normBounds[3], sh).coerceAtLeast((t + 1).coerceAtMost(sh - 1))
            val rect = Rect(l, t, r, b)
            return rect to (rect.centerX() to rect.centerY())
        }
        if (normPoint != null) {
            val px = SkydiveAnnotations.denorm(normPoint.first, sw)
            val py = SkydiveAnnotations.denorm(normPoint.second, sh)
            return null to (px to py)
        }
        return null to null
    }

    fun editorShortcut(shortcut: String): Pair<Boolean, String> {
        val (_, root) = focusedInspectableRoot()
            ?: return false to "No accessible screen available for text editing."
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return false to "No focused editable text field found."
        if (!node.isEditable || node.isPassword || SkydiveEditor.sensitive(node.inputType)) {
            return false to "Refusing to run editing shortcuts on a sensitive or non-editable field."
        }
        val ime = inputMethod
        val info = ime?.currentInputEditorInfo
        if (info != null && (info.packageName != node.packageName?.toString() || SkydiveEditor.sensitive(info.inputType))) {
            return false to "Refusing to run editing shortcuts on a sensitive input session."
        }
        val connection = if (info != null && ime.currentInputStarted) ime.currentInputConnection else null
        val key = shortcut.trim().lowercase()
        val menuAction = when (key) {
            "select_all" -> android.R.id.selectAll
            "copy" -> android.R.id.copy
            "cut" -> android.R.id.cut
            "paste" -> android.R.id.paste
            "undo" -> android.R.id.undo
            "redo" -> android.R.id.redo
            else -> null
        }
        if (menuAction != null) {
            if (connection != null) {
                connection.performContextMenuAction(menuAction)
                return true to "Executed $key."
            }
            if (key == "select_all") {
                val len = if (node.isShowingHintText) 0 else node.text?.length ?: 0
                if (len <= 0) return false to "Field is empty."
                val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
                })
                return ok to if (ok) "Selected all text." else "Could not select all text."
            }
            val a11yAction = when (key) {
                "copy" -> AccessibilityNodeInfo.ACTION_COPY
                "cut" -> AccessibilityNodeInfo.ACTION_CUT
                "paste" -> AccessibilityNodeInfo.ACTION_PASTE
                else -> null
            }
            if (a11yAction != null && node.performAction(a11yAction)) {
                return true to "Executed $key."
            }
            return false to "Editor did not support $key."
        }
        if (connection == null) return false to "No active editor connection for $key."
        val (code, meta) = when (key) {
            "word_left" -> KeyEvent.KEYCODE_DPAD_LEFT to KeyEvent.META_CTRL_ON
            "word_right" -> KeyEvent.KEYCODE_DPAD_RIGHT to KeyEvent.META_CTRL_ON
            "line_start" -> KeyEvent.KEYCODE_MOVE_HOME to 0
            "line_end" -> KeyEvent.KEYCODE_MOVE_END to 0
            "doc_start" -> KeyEvent.KEYCODE_MOVE_HOME to KeyEvent.META_CTRL_ON
            "doc_end" -> KeyEvent.KEYCODE_MOVE_END to KeyEvent.META_CTRL_ON
            "select_left" -> KeyEvent.KEYCODE_DPAD_LEFT to KeyEvent.META_SHIFT_ON
            "select_right" -> KeyEvent.KEYCODE_DPAD_RIGHT to KeyEvent.META_SHIFT_ON
            "select_up" -> KeyEvent.KEYCODE_DPAD_UP to KeyEvent.META_SHIFT_ON
            "select_down" -> KeyEvent.KEYCODE_DPAD_DOWN to KeyEvent.META_SHIFT_ON
            "select_line_start" -> KeyEvent.KEYCODE_MOVE_HOME to KeyEvent.META_SHIFT_ON
            "select_line_end" -> KeyEvent.KEYCODE_MOVE_END to KeyEvent.META_SHIFT_ON
            "select_word_left" -> KeyEvent.KEYCODE_DPAD_LEFT to (KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
            "select_word_right" -> KeyEvent.KEYCODE_DPAD_RIGHT to (KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
            else -> return false to "Unsupported editor shortcut: $shortcut."
        }
        val now = SystemClock.uptimeMillis()
        connection.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
        connection.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta))
        return true to "Executed $key."
    }

    override fun onDestroy() {
        screenshotExecutor.shutdownNow()
        super.onDestroy()
    }

    // The non-interactive pill outlives the foreground session.
    private var endAlert: View? = null

    internal fun dismissEndAlert() {
        val banner = endAlert ?: return
        endAlert = null
        if (banner.parent != null) getSystemService(WindowManager::class.java)?.removeViewImmediate(banner)
    }

    internal fun keepEndPill(pill: View, durationMs: Long) {
        dismissEndAlert()
        endAlert = pill
        pill.postDelayed({ if (endAlert === pill) dismissEndAlert() }, durationMs)
    }

    // Some editors offer an Android input connection without exposing a view tree.
    // A new input session retires old pictures, even for two fields in the same window.
    class Binding(val window: Int, val app: String) {
        fun matches(id: Int, pkg: String?, type: Int) =
            window == id && app.isNotBlank() && app == pkg &&
                type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT && !SkydiveEditor.sensitive(type)
    }
    private var binding: Binding? = null

    internal fun clearBinding() { binding = null }

    override fun onCreateInputMethod() = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            val active = SkydiveForeground.active ?: return
            val window = windows.firstOrNull { it.isFocused }
            binding = if (window != null && window.isActive && attribute.packageName != null)
                Binding(window.id, attribute.packageName) else null
            active.observe()
        }
        override fun onFinishInput() {
            super.onFinishInput()
            binding = null
            SkydiveForeground.active?.observe()
        }
    }

    data class Target(val id: Int, val app: String, val keyboard: Int?, val editor: AccessibilityNodeInfo?,
                      val input: Binding? = null)
    fun target(): Target? {
        if (instance !== this || getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked ||
            !getSystemService(PowerManager::class.java)!!.isInteractive) return null
        val all = windows
        val focused = all.firstOrNull { it.isFocused } ?: return null
        if (focused.displayId != 0) return null
        if (binding?.window != focused.id) binding = null
        val root = focused.root
        // A system window must identify itself through its tree, never a stale editor binding.
        if (focused.type != AccessibilityWindowInfo.TYPE_APPLICATION && root == null) return null
        val input = if (root == null) {
            val bound = binding ?: return null
            val ime = inputMethod ?: return null
            val info = ime.currentInputEditorInfo ?: return null
            if (!focused.isActive || !ime.currentInputStarted || ime.currentInputConnection == null ||
                !bound.matches(focused.id, info.packageName, info.inputType)) return null
            bound
        } else null
        val pkg = root?.packageName?.toString() ?: input?.app ?: return null
        if (pkg == packageName || !navigationAllowed(focused.type, pkg, root)) return null
        val field = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (field != null && (field.isPassword || SkydiveEditor.sensitive(field.inputType))) return null
        return Target(focused.id, pkg, all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.id,
            field?.takeIf { it.isEditable }, input)
    }
}

// Match specific panel contents because System UI also owns confirmation dialogs.
private val systemPanelIds = listOf(
    "notification_stack_scroller", "qs_panel", "quick_settings_panel",
    "volume_panel_expand_view_contents"
)

private fun AccessibilityNodeInfo.isNavigationPanel(): Boolean {
    if (systemPanelIds.any { findAccessibilityNodeInfosByViewId("com.android.systemui:id/$it").isNotEmpty() })
        return true

    // Compose exposes VolumePanel on a virtual node that Android's ID search can miss.
    // Look only near the root so unrelated dialogs never require a full tree walk.
    val pending = ArrayDeque<AccessibilityNodeInfo>()
    pending.add(this)
    var remaining = 24
    while (pending.isNotEmpty()) {
        val node = pending.removeFirst()
        if (node.viewIdResourceName == "com.android.systemui:id/VolumePanel") return true
        for (i in 0 until minOf(node.childCount, remaining)) {
            remaining--
            node.getChild(i)?.let(pending::addLast)
        }
    }
    return false
}

internal fun protectedDialogReason(type: Int, pkg: String, root: AccessibilityNodeInfo?): String? {
    if (navigationAllowed(type, pkg, root)) return null
    return when (pkg) {
        "com.android.permissioncontroller", "com.google.android.permissioncontroller" ->
            "Android protects this permission prompt so Joyride cannot inspect or tap it. Ask the user to tap Allow or Don't allow manually, then wait."
        "com.android.packageinstaller", "com.google.android.packageinstaller" ->
            "Android protects this app installer prompt so Joyride cannot inspect or tap it. Ask the user to confirm or cancel manually, then wait."
        "com.android.systemui" ->
            "Android protects this System UI dialog so Joyride cannot inspect or tap it. Ask the user to respond to the dialog manually, then wait."
        else -> "This screen cannot be inspected or controlled."
    }
}

internal fun navigationAllowed(type: Int, pkg: String, root: AccessibilityNodeInfo?): Boolean {
    if (type != AccessibilityWindowInfo.TYPE_APPLICATION && type != AccessibilityWindowInfo.TYPE_SYSTEM) return false
    return when (pkg) {
        "com.android.systemui" -> root?.isNavigationPanel() == true
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller" -> false
        else -> type == AccessibilityWindowInfo.TYPE_APPLICATION
    }
}
