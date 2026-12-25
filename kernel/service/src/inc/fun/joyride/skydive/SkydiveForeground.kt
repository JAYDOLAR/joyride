package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.*
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.R
import inc.`fun`.joyride.StartWidget
import inc.`fun`.joyride.AiProvider
import inc.`fun`.joyride.GeminiApiKeyStore
import inc.`fun`.joyride.GeminiImageDetail
import inc.`fun`.joyride.GeminiScreenSettings
import inc.`fun`.joyride.GeminiUsageStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

class SkydiveForeground : android.app.Service() {
    companion object {
        private val current = MutableStateFlow<SkydiveForeground?>(null)
        val session = current.asStateFlow()
        val active get() = current.value
    }
    private val main = Handler(Looper.getMainLooper())
    private val timing by lazy { JSONObject(assets.open("skydive/timing.json").bufferedReader()
        .use { it.readText() }) }
    private val transport get() = timing.getJSONObject("transport")
    val handshake get() = transport.getInt("skydiveHandshakeMs")
    private val deadline = Runnable { end("Connection timed out") }
    private val start = SystemClock.elapsedRealtime()
    private lateinit var ax: SkydiveWindows
    private lateinit var screen: Rect
    private var controls: SkydiveOverlays? = null
    private var gesture: SkydiveGesture? = null
    private var peer: SkydivePeer? = null
    private var gemini: GeminiLivePeer? = null
    private var geminiImageDetail = GeminiImageDetail.STANDARD
    private var target: SkydiveWindows.Target? = null
    private var serial = 0L
    private var w = 0
    private var h = 0
    private var count = 0
    // Use the encoder clock. Main-thread delivery can batch several callbacks.
    private var secondStart = 0L
    private var inSecond = 0
    private var peak = 0
    @Volatile var generation = -1L
        private set
    private val locked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = end("Screen locked")
    }
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { end(); stopSelf(); return START_NOT_STICKY }
        if (active != null) return START_NOT_STICKY
        val projection = intent?.getParcelableExtra("projection", Intent::class.java)
        val task = intent?.getStringExtra("task")
        val provider = AiProvider.parse(intent?.getStringExtra("provider"))
        val access = SkydiveWindows.instance
        val credentialsReady = provider != AiProvider.GEMINI || GeminiApiKeyStore(this).configured
        if (access == null || task == null || !credentialsReady ||
            (provider == AiProvider.OPENAI && projection == null)) {
            stopSelf()
            return START_NOT_STICKY
        }
        ax = access
        ax.dismissEndAlert()
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel("session", getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, "session").setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(getString(R.string.session_active)).setContentText("Tap to stop sharing and control")
            .setContentIntent(stop).setOngoing(true).build()
        val serviceType = if (provider == AiProvider.GEMINI) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                if (task.isEmpty()) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        try {
            startForeground(1, note, serviceType)
        } catch (failure: Exception) {
            Log.w("Joyride", "Could not enter foreground for session", failure)
            Toast.makeText(this, "Could not start Joyride voice service. Open Joyride and try again.", Toast.LENGTH_SHORT).show()
            stopSelf()
            return START_NOT_STICKY
        }
        JoyrideLog.init(this)
        current.value = this
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        try {
            screen = ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
            controls = SkydiveOverlays(ax, timing.getJSONObject("overlay").getLong("announcementMs"))
            gesture = SkydiveGesture(ax, screen, controls!!, timing.getJSONObject("input").getLong("skydiveHoldMs"))
            MainActivity.update(getString(R.string.connecting))
            StartWidget.refresh(this)
            check(ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
            if (provider == AiProvider.GEMINI) {
                val settings = GeminiScreenSettings(this)
                geminiImageDetail = settings.imageDetail
                val cap = captureSize(geminiImageDetail.shortEdge)
                JoyrideLog.i("session.start", "provider=GEMINI screen=${screen.width()}x${screen.height()} capture=${cap.first}x${cap.second} model=${settings.selectedModelId} pace=${settings.pace.name} detail=${settings.imageDetail.name} mediaRes=${settings.mediaResolution.name}")
                gemini = GeminiLivePeer(this, cap, settings).also { it.start() }
            } else {
                val cap = captureSize()
                JoyrideLog.i("session.start", "provider=OPENAI screen=${screen.width()}x${screen.height()} capture=${cap.first}x${cap.second}")
                peer = SkydivePeer(this, task, projection!!, cap).also { it.start() }
            }
            main.postDelayed(deadline, handshake.toLong())
            main.postDelayed({ end(getString(R.string.pill_timeout), timedOut = true) },
                transport.getLong("skydiveCallMs"))
        } catch (_: Exception) { end("Could not start screen sharing. Check app control and try again.") }
        return START_NOT_STICKY
    }

    fun connected(voice: Boolean) {
        if (active !== this) return
        main.removeCallbacks(deadline)
        controls?.connected(voice)
        MainActivity.update(getString(if (voice) R.string.listening else R.string.working))
        observe()
        JoyrideLog.i("session.connected", "elapsedMs=${SystemClock.elapsedRealtime() - start} voice=$voice")
    }

    private fun captureSize(shortEdge: Int = 540) =
        SkydiveVideo.captureSize(screen.width(), screen.height(), shortEdge)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::screen.isInitialized) observe()
    }

    fun observe() {
        if (active !== this) return
        val bounds = ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val resized = bounds != screen
        val next = runCatching { ax.target() }.getOrNull()
        if (!resized && target == next) return
        if (resized) {
            // The gesture mapper shares this Rect. Invalidate old coordinates even
            // when the same app and focused view survive rotation.
            screen.set(bounds)
            w = 0
            h = 0
            peer?.resize(captureSize())
            gemini?.resize(captureSize(geminiImageDetail.shortEdge))
        }
        controls?.targetChanged(next != null)
        val prevApp = target?.app.orEmpty()
        target = next
        interruptInput()
        JoyrideLog.d("session.window_change", "prev=${prevApp.ifEmpty { "-" }} next=${next?.app ?: "-"} gen=$generation resized=$resized")
    }

    fun interruptInput() {
        generation = if (target == null) -1L else ++serial
        gesture?.cancel()
        peer?.interrupt()
        gemini?.interrupt()
    }

    fun screenshot(width: Int, height: Int, quality: Int, done: (ByteArray?, IntArray?, String?, Boolean) -> Unit) =
        ax.screenshotJpeg(width, height, quality, done)

    fun installedApps(forceRefresh: Boolean = false) = ax.installedApps(forceRefresh)

    fun openApp(query: String) = ax.openApp(query)

    fun openUrl(url: String) = ax.openUrl(url)

    fun deviceState() = ax.deviceState()

    fun foregroundPackage() = ax.foregroundPackage()

    fun deviceControl(command: String, value: Int?, text: String? = null) = ax.deviceControl(command, value, text)

    fun systemAction(name: String, done: (Boolean, String) -> Unit) = ax.systemAction(name, done)

    fun systemGesture(
        gesture: String,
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
        done: (Boolean, String) -> Unit,
    ) {
        if (isApprovalShowing) return done(false, "Waiting for user to tap Allow or Cancel on Joyride's confirmation prompt.")
        ax.systemGesture(
            gesture, normX, normY, normX1, normY1, normX2, normY2, normSpan,
            durationMs, holdMs, customPaths,
            { x, y, dur -> controls?.point(x, y, true, dur.coerceAtMost(240L)) },
            done,
        )
    }

    fun screenElements() = ax.screenElements()

    val isApprovalShowing get() = controls?.isApprovalShowing == true

    internal fun requestApproval(request: ApprovalRequest, done: (Boolean) -> Unit) {
        val overlay = controls ?: return done(false)
        overlay.requestApproval(request, done)
    }

    fun clickElement(
        elementId: Int?,
        query: String?,
        actionLabel: String? = null,
        done: (Boolean, String, List<Map<String, Any>>?) -> Unit,
    ) {
        if (isApprovalShowing) return done(false, "Waiting for user to tap Allow or Cancel on Joyride's confirmation prompt.", null)
        ax.clickElement(elementId, query, { x, y -> controls?.point(x, y, true, 160) }, done, actionLabel)
    }

    fun longPress(
        elementId: Int?,
        query: String?,
        normX: Int?,
        normY: Int?,
        durationMs: Long,
        done: (Boolean, String, List<Map<String, Any>>?) -> Unit,
    ) {
        if (isApprovalShowing) return done(false, "Waiting for user to tap Allow or Cancel on Joyride's confirmation prompt.", null)
        ax.longPress(elementId, query, normX, normY, durationMs, { x, y, hold ->
            controls?.point(x, y, true, minOf(hold, 240L))
        }, done)
    }

    fun doubleTap(
        elementId: Int?,
        query: String?,
        normX: Int?,
        normY: Int?,
        done: (Boolean, String, List<Map<String, Any>>?) -> Unit,
    ) {
        if (isApprovalShowing) return done(false, "Waiting for user to tap Allow or Cancel on Joyride's confirmation prompt.", null)
        ax.doubleTap(elementId, query, normX, normY, { x, y -> controls?.point(x, y, true, 140) }, done)
    }

    fun setText(
        text: String,
        target: String?,
        elementId: Int?,
        append: Boolean,
        submit: Boolean,
        done: (Boolean, String) -> Unit,
    ) {
        if (isApprovalShowing) return done(false, "Waiting for user to tap Allow or Cancel on Joyride's confirmation prompt.")
        ax.setText(text, target, elementId, append, submit, { x, y -> controls?.point(x, y, true, 160) }, done)
    }

    fun showBanner(text: String): Pair<Boolean, String> {
        val overlay = controls ?: return false to "Overlay is not available."
        val ok = overlay.announce(text.trim())
        return ok to if (ok) "Displayed banner." else "Banner text was empty or too long."
    }

    fun pointCursor(
        elementId: Int?,
        query: String?,
        normX: Int?,
        normY: Int?,
        press: Boolean,
        durationMs: Long,
    ): Pair<Boolean, String> {
        val overlay = controls ?: return false to "Overlay is not available."
        val normPoint = if (normX != null && normY != null) normX to normY else null
        val (_, center) = ax.resolveElementRect(elementId, query, null, normPoint)
        if (center == null) return false to "Could not find target to point at."
        overlay.point(center.first.toFloat(), center.second.toFloat(), press, durationMs.coerceIn(100L, 1_500L))
        return true to "Moved cursor to target."
    }

    fun annotateScreen(
        mode: String,
        elementId: Int?,
        query: String?,
        normPoints: List<Int>?,
        normBounds: List<Int>?,
        text: String?,
        color: String?,
        sizeDp: Float?,
    ): Pair<Boolean, String> {
        val overlay = controls ?: return false to "Overlay is not available."
        val sw = screen.width().coerceAtLeast(1)
        val sh = screen.height().coerceAtLeast(1)
        val density = ax.resources.displayMetrics.density
        val pad = (6f * density).toInt().coerceAtLeast(4)
        val normalizedMode = mode.trim().lowercase()
        if (normalizedMode == "clear") {
            val ok = overlay.draw(JSONObject().put("clear", true), sw, sh)
            return ok to if (ok) "Cleared annotations and banner." else "Could not clear overlay."
        }
        val strokePx = ((sizeDp ?: 4f).coerceIn(1f, 20f) * density).coerceIn(1f, 64f)
        val textPx = ((sizeDp ?: 18f).coerceIn(14f, 32f) * density).coerceIn(1f, 64f)
        val inkColor = SkydiveAnnotations.normalizeColor(color, if (normalizedMode == "text") "white" else "blue")

        fun addStroke(pxPoints: List<Int>): Boolean {
            if (pxPoints.size < 2 || pxPoints.size % 2 != 0) return false
            val payload = JSONObject()
                .put("xy", org.json.JSONArray(pxPoints))
                .put("color", inkColor)
                .put("size", strokePx.toDouble())
            return overlay.draw(payload, sw, sh)
        }

        fun addCaption(anchorX: Int, anchorY: Int, label: String): Boolean {
            val payload = JSONObject()
                .put("xy", org.json.JSONArray(listOf(anchorX, anchorY)))
                .put("color", SkydiveAnnotations.normalizeColor(color, "white"))
                .put("size", textPx.toDouble())
                .put("text", label.trim())
            return overlay.draw(payload, sw, sh)
        }

        val firstPoint = if (normPoints != null && normPoints.size >= 2) normPoints[0] to normPoints[1] else null
        val (rect, center) = ax.resolveElementRect(elementId, query, normBounds, firstPoint)

        val ok = when (normalizedMode) {
            "stroke" -> {
                if (normPoints == null || normPoints.size < 2 || normPoints.size % 2 != 0 || normPoints.size > 8192)
                    return false to "Provide an even points list [x1,y1,x2,y2,...] (0-1000)."
                val px = ArrayList<Int>(normPoints.size)
                for (i in normPoints.indices step 2) {
                    px.add(SkydiveAnnotations.denorm(normPoints[i], sw))
                    px.add(SkydiveAnnotations.denorm(normPoints[i + 1], sh))
                }
                addStroke(px)
            }
            "highlight_box" -> {
                val r = rect ?: return false to "Provide element_id, query, or bounds [l,t,r,b]."
                overlay.point(r.exactCenterX(), r.exactCenterY(), false, 180)
                val drew = addStroke(SkydiveAnnotations.boxPoints(r.left, r.top, r.right, r.bottom, sw, sh, pad))
                if (drew && !text.isNullOrBlank()) {
                    val (axX, axY) = SkydiveAnnotations.captionAnchor(r.left, r.top, r.right, r.bottom, sw, sh, pad)
                    addCaption(axX, axY, text)
                }
                drew
            }
            "circle" -> {
                val r = rect ?: run {
                    val c = center ?: return false to "Provide element_id, query, bounds, or points [cx,cy]."
                    val rad = (44f * density).toInt()
                    Rect(c.first - rad, c.second - rad, c.first + rad, c.second + rad)
                }
                overlay.point(r.exactCenterX(), r.exactCenterY(), false, 180)
                val drew = addStroke(SkydiveAnnotations.ellipsePoints(r.left, r.top, r.right, r.bottom, sw, sh, pad))
                if (drew && !text.isNullOrBlank()) {
                    val (axX, axY) = SkydiveAnnotations.captionAnchor(r.left, r.top, r.right, r.bottom, sw, sh, pad)
                    addCaption(axX, axY, text)
                }
                drew
            }
            "underline" -> {
                val r = rect ?: return false to "Provide element_id, query, or bounds [l,t,r,b]."
                overlay.point(r.exactCenterX(), r.bottom.toFloat(), false, 180)
                val drew = addStroke(SkydiveAnnotations.underlinePoints(r.left, r.bottom, r.right, sw, sh, pad))
                if (drew && !text.isNullOrBlank()) {
                    val (axX, axY) = SkydiveAnnotations.captionAnchor(r.left, r.top, r.right, r.bottom, sw, sh, pad)
                    addCaption(axX, axY, text)
                }
                drew
            }
            "arrow" -> {
                if (normPoints == null || normPoints.size != 4)
                    return false to "Provide points [x1,y1,x2,y2] (0-1000) for arrow."
                val x1 = SkydiveAnnotations.denorm(normPoints[0], sw)
                val y1 = SkydiveAnnotations.denorm(normPoints[1], sh)
                val x2 = SkydiveAnnotations.denorm(normPoints[2], sw)
                val y2 = SkydiveAnnotations.denorm(normPoints[3], sh)
                overlay.point(x2.toFloat(), y2.toFloat(), false, 200)
                val drew = addStroke(SkydiveAnnotations.arrowPoints(x1, y1, x2, y2, sw, sh))
                if (drew && !text.isNullOrBlank()) addCaption(x1, y1, text)
                drew
            }
            "text" -> {
                if (text.isNullOrBlank()) return false to "Provide non-empty text for text mode."
                val anchor = if (rect != null) {
                    SkydiveAnnotations.captionAnchor(rect.left, rect.top, rect.right, rect.bottom, sw, sh, pad)
                } else center ?: return false to "Provide element_id, query, bounds, or points [x,y]."
                overlay.point(anchor.first.toFloat(), anchor.second.toFloat(), false, 160)
                addCaption(anchor.first, anchor.second, text)
            }
            else -> return false to "Unsupported mode: $mode. Use stroke, highlight_box, circle, underline, arrow, text, or clear."
        }
        return ok to if (ok) "Drew $normalizedMode annotation." else "Could not draw annotation on the current screen."
    }

    fun editorShortcut(shortcut: String) = ax.editorShortcut(shortcut)

    fun endSoon(reason: String = "Session ended", delayMs: Long = 250L) {
        main.postDelayed({ end(reason) }, delayMs)
    }

    internal fun geminiUsage() = gemini?.usageSnapshot()

    fun frame(epoch: Long, stamp: Long, width: Int, height: Int): Boolean {
        if (active !== this || epoch != generation || epoch < 0) return false
        // The encoder can still have a picture from the previous orientation queued.
        if ((width > height) != (screen.width() > screen.height())) return false
        if (w != 0 && (w != width || h != height)) {
            end("Video resolution changed")
            return false
        }
        w = width
        h = height
        if (stamp - secondStart >= 1000) {
            secondStart = stamp
            inSecond = 0
        }
        peak = maxOf(peak, ++inSecond)
        if (++count == 1) Log.i("Joyride", "First picture ${w}x$h in ${SystemClock.elapsedRealtime()-start} ms")
        return true
    }

    fun dispatch(method: String, p: JSONObject, done: (Boolean) -> Unit) {
        if (active !== this) return done(false)
        if (isApprovalShowing && method != "skydive_label" && method != "skydive_ink") return done(false)
        if (method == "drag" && p.optString("phase") == "cancel") {
            gesture?.cancel(p.optLong("gesture_id", -1))
            return done(true)
        }
        observe()
        val window = target ?: return done(false)
        if (p.optLong("input_window", -1) != generation || w == 0) return done(false)
        // Shortcuts and typing can start an action without moving the pointer.
        if (method == "press_key" || method == "type_text") controls?.dismissGreeting()
        try {
            when (method) {
                "skydive_label" -> done(controls?.announce(p.getString("text")) == true)
                "skydive_ink" -> done(controls?.draw(p, w, h) == true)
                "type_text" -> done(SkydiveEditor.apply(ax, window, p, p.getString("text")))
                "press_key" -> done(when (p.getString("key").lowercase()) {
                    "back","esc","escape","browser_back","browserback","alt+left" ->
                        ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    "spotlight" -> {
                        val home = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                        val pkg = home?.activityInfo?.packageName ?: return done(false)
                        ax.startActivity(Intent(Intent.ACTION_ALL_APPS).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    }
                    else -> SkydiveEditor.apply(ax, window, p, null)
                })
                else -> gesture!!.apply(method, p, w, h, done)
            }
        } catch (_: Exception) { done(false) }
    }

    fun end(reason: String? = null, timedOut: Boolean = false, accessDenied: Boolean = false) {
        if (active !== this) return
        current.value = null
        ax.clearBinding()
        generation = -1
        main.removeCallbacksAndMessages(null)
        gesture?.cancel()
        unregisterReceiver(locked)
        peer?.close()
        gemini?.let { session ->
            val usage = session.usageSnapshot()
            if (!GeminiUsageStore(this).saveLastSession(usage))
                Log.w("Joyride", "Could not save Gemini usage summary")
            session.close()
        }
        val pillShown = try {
            timedOut && reason != null && controls?.showEndPill(reason) == true
        } catch (e: RuntimeException) {
            Log.w("Joyride", "Could not show timeout message", e)
            false
        }
        if (!pillShown) controls?.close()
        StartWidget.refresh(this)
        if (reason == null && count > 0) StartWidget.sessionCompleted(this)
        if (accessDenied) {
            MainActivity.skydiveDenied()
            // We sent the user home for startup. Don't interrupt another app
            // if they moved on while waiting for the server.
            runCatching {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val launcher = packageManager.resolveActivity(home, 0)?.activityInfo?.packageName
                if (launcher != null && ax.target()?.app == launcher) {
                    ax.startActivity(Intent(ax, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }.onFailure { Log.w("Joyride", "Could not return to Joyride") }
        } else MainActivity.update(reason.orEmpty())
        val message = reason ?: "Session ended"
        if (reason != null && !pillShown && !accessDenied) Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        JoyrideLog.i("session.end", "reason=\"$message\" durationMs=${SystemClock.elapsedRealtime() - start} frames=$count peakFps=$peak")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() { end(); super.onDestroy() }
}
