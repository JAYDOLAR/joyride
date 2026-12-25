package inc.`fun`.joyride.skydive

import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.WindowManager.LayoutParams.*
import android.widget.*
import inc.`fun`.joyride.R
import org.json.JSONObject
import kotlin.math.roundToInt

/** The cursor, ink and messages never intercept user touches. */
internal class SkydiveOverlays(private val ax: SkydiveWindows, announcementMs: Long) : AutoCloseable {
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private fun dp(v: Int) = (v * ax.resources.displayMetrics.density).roundToInt()
    private fun layout(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
    private val topInset = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
    private val banner = SkydiveAnnouncement(ax, announcementMs)
    private val ink = SkydiveInk(ax)
    private val pointer = SkydivePointer(ax)
    private var approvalView: View? = null
    private var approvalDone: ((Boolean) -> Unit)? = null
    private val approvalTimeout = Runnable { finishApproval(false) }
    val isApprovalShowing get() = approvalView != null
    private val layer = FrameLayout(ax).apply {
        clipChildren = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ink, MATCH_PARENT, MATCH_PARENT)
        addView(pointer, MATCH_PARENT, MATCH_PARENT)
        addView(banner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { setMargins(dp(16), topInset + dp(8), dp(16), dp(48)) })
    }
    init {
        pointer.connecting()
        wm.addView(layer, layout(MATCH_PARENT, MATCH_PARENT, FLAG_NOT_TOUCHABLE or FLAG_KEEP_SCREEN_ON))
    }

    fun connected(voice: Boolean) {
        if (voice) pointer.greet() else pointer.finishConnecting()
    }

    fun dismissGreeting() = pointer.dismissGreeting()

    fun announce(value: String) = banner.show(value).also { if (it) pointer.dismissGreeting() }

    fun draw(params: JSONObject, width: Int, height: Int): Boolean {
        if (!layer.isAttachedToWindow) return false
        if (params.optBoolean("clear")) {
            ink.clear()
            banner.dismiss()
            return true
        }
        return ink.add(params, width, height).also { if (it) pointer.dismissGreeting() }
    }

    fun point(x: Float, y: Float, press: Boolean, travelMs: Long = 100) {
        pointer.point(x, y, press, travelMs)
    }

    fun requestApproval(request: ApprovalRequest, done: (Boolean) -> Unit) {
        if (approvalView != null) return done(false)
        if (!layer.isAttachedToWindow ||
            ax.getSystemService(android.app.KeyguardManager::class.java)!!.isKeyguardLocked ||
            !ax.getSystemService(android.os.PowerManager::class.java)!!.isInteractive) {
            return done(false)
        }
        val card = LinearLayout(ax).apply {
            orientation = LinearLayout.VERTICAL
            elevation = dp(10).toFloat()
            setPadding(dp(20), dp(16), dp(20), dp(16))
            background = GradientDrawable().apply {
                setColor(0xff1b1b1f.toInt())
                cornerRadius = dp(28).toFloat()
                setStroke(maxOf(1, dp(1)), 0xff2c2c33.toInt())
            }
            val badge = TextView(ax).apply {
                text = request.risk
                textSize = 11f
                setTextColor(0xffd2e7ff.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                letterSpacing = 0.03f
                setPadding(dp(11), dp(5), dp(11), dp(5))
                background = GradientDrawable().apply {
                    setColor(0xff173152.toInt())
                    cornerRadius = dp(100).toFloat()
                }
            }
            addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(TextView(ax).apply {
                text = request.title
                textSize = 17f
                letterSpacing = -0.01f
                setTextColor(0xffefeff4.toInt())
                typeface = Typeface.create(Typeface.SANS_SERIF, 700, false)
                setPadding(0, dp(12), 0, 0)
            })
            addView(TextView(ax).apply {
                text = request.detail
                textSize = 13.5f
                setTextColor(0xffa4a4ae.toInt())
                setPadding(0, dp(4), 0, 0)
            })
            addView(TextView(ax).apply {
                text = "Only you can approve · Auto-cancels in 25s"
                textSize = 11.5f
                setTextColor(0xff7e7e88.toInt())
                setPadding(0, dp(10), 0, dp(14))
            })
            val buttons = LinearLayout(ax).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                val denyBtn = TextView(ax).apply {
                    text = "Cancel"
                    textSize = 14f
                    setTextColor(0xffefeff4.toInt())
                    typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
                    gravity = Gravity.CENTER
                    minimumHeight = dp(44)
                    setPadding(dp(18), dp(8), dp(18), dp(8))
                    background = GradientDrawable().apply {
                        setColor(0xff25252b.toInt())
                        cornerRadius = dp(100).toFloat()
                    }
                    setOnClickListener { finishApproval(false) }
                }
                val allowBtn = TextView(ax).apply {
                    text = "Allow once"
                    textSize = 14f
                    setTextColor(0xff001a36.toInt())
                    typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
                    gravity = Gravity.CENTER
                    minimumHeight = dp(44)
                    setPadding(dp(20), dp(8), dp(20), dp(8))
                    background = GradientDrawable().apply {
                        setColor(0xff459dff.toInt())
                        cornerRadius = dp(100).toFloat()
                    }
                    setOnClickListener { finishApproval(true) }
                }
                addView(denyBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = dp(10)
                })
                addView(allowBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val params = layout(
            (ax.resources.displayMetrics.widthPixels - dp(32)).coerceAtMost(dp(420)),
            WRAP_CONTENT,
            FLAG_NOT_FOCUSABLE,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(18)
            title = "Joyride permission confirmation"
        }
        approvalDone = done
        approvalView = card
        try {
            wm.addView(card, params)
            card.postDelayed(approvalTimeout, 25_000L)
        } catch (_: RuntimeException) {
            approvalView = null
            approvalDone = null
            done(false)
        }
    }

    private fun finishApproval(approved: Boolean) {
        val view = approvalView ?: return
        val callback = approvalDone
        approvalView = null
        approvalDone = null
        view.removeCallbacks(approvalTimeout)
        if (view.parent != null) runCatching { wm.removeViewImmediate(view) }
        callback?.invoke(approved)
    }

    fun targetChanged(available: Boolean) {
        ink.clear()
        pointer.targetChanged(available)
        banner.dismiss()
    }

    fun showEndPill(message: String): Boolean {
        if (SkydiveWindows.instance !== ax || layer.parent == null ||
            ax.getSystemService(android.app.KeyguardManager::class.java)!!.isKeyguardLocked ||
            !ax.getSystemService(android.os.PowerManager::class.java)!!.isInteractive) return false
        close()
        val icon = ax.getDrawable(R.drawable.cursor)!!.apply { setBounds(0, 0, dp(18), dp(18)) }
        val notice = TextView(ax).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = GradientDrawable().apply {
                setColor(0xff101014.toInt())
                cornerRadius = dp(32).toFloat()
                setStroke(maxOf(1, dp(1) - 1), 0x55ffffff)
            }
            text = message
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = dp(7)
            setPadding(dp(17), dp(8), dp(17), dp(8))
            minimumHeight = dp(36)
        }
        wm.addView(notice, layout(WRAP_CONTENT, WRAP_CONTENT, FLAG_NOT_TOUCHABLE).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(6)
            title = "Joyride session end"
        })
        ax.keepEndPill(notice, 5_000L)
        return true
    }

    override fun close() {
        finishApproval(false)
        targetChanged(false)
        if (layer.parent != null) wm.removeViewImmediate(layer)
    }
}
