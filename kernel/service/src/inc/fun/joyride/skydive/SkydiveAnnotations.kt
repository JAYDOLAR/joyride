package inc.`fun`.joyride.skydive

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal object SkydiveAnnotations {
    private val HEX_COLOR = Regex("""^#[0-9a-fA-F]{6}$""")

    fun normalizeColor(raw: String?, fallback: String): String {
        val value = raw?.trim()?.lowercase().orEmpty()
        return when (value) {
            "blue", "red", "green" -> value
            "yellow" -> "#ffd60a"
            "orange" -> "#ff9f0a"
            "purple" -> "#bf5af2"
            "white" -> "#ffffff"
            "black" -> "#111114"
            else -> if (HEX_COLOR.matches(value)) value else fallback
        }
    }

    fun denorm(norm: Int, extent: Int): Int {
        if (extent <= 1) return 0
        return ((norm.coerceIn(0, 1000).toLong() * (extent - 1)) / 1000L)
            .toInt().coerceIn(0, extent - 1)
    }

    private fun clamp(v: Int, maxExclusive: Int): Int =
        v.coerceIn(0, (maxExclusive - 1).coerceAtLeast(0))

    fun boxPoints(left: Int, top: Int, right: Int, bottom: Int, width: Int, height: Int, pad: Int): List<Int> {
        val l = clamp(left - pad, width)
        val t = clamp(top - pad, height)
        val r = clamp(right + pad, width)
        val b = clamp(bottom + pad, height)
        return listOf(l, t, r, t, r, b, l, b, l, t)
    }

    fun ellipsePoints(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        width: Int,
        height: Int,
        pad: Int,
        segments: Int = 28,
    ): List<Int> {
        val cx = (left + right) / 2.0
        val cy = (top + bottom) / 2.0
        val rx = ((right - left) / 2.0 + pad).coerceAtLeast(8.0)
        val ry = ((bottom - top) / 2.0 + pad).coerceAtLeast(8.0)
        val out = ArrayList<Int>((segments + 1) * 2)
        for (i in 0..segments) {
            val angle = (2.0 * PI * i) / segments
            out.add(clamp((cx + rx * cos(angle)).roundToInt(), width))
            out.add(clamp((cy + ry * sin(angle)).roundToInt(), height))
        }
        return out
    }

    fun underlinePoints(left: Int, bottom: Int, right: Int, width: Int, height: Int, pad: Int): List<Int> {
        val y = clamp(bottom + pad, height)
        return listOf(clamp(left, width), y, clamp(right, width), y)
    }

    fun arrowPoints(x1: Int, y1: Int, x2: Int, y2: Int, width: Int, height: Int): List<Int> {
        val sx = clamp(x1, width)
        val sy = clamp(y1, height)
        val ex = clamp(x2, width)
        val ey = clamp(y2, height)
        val len = hypot((ex - sx).toDouble(), (ey - sy).toDouble())
        if (len < 6.0) return listOf(sx, sy, ex, ey)
        val head = (len * 0.22).coerceIn(18.0, 56.0)
        val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
        val spread = 0.50 // ~28.6 degrees
        val w1x = clamp((ex - head * cos(angle - spread)).roundToInt(), width)
        val w1y = clamp((ey - head * sin(angle - spread)).roundToInt(), height)
        val w2x = clamp((ex - head * cos(angle + spread)).roundToInt(), width)
        val w2y = clamp((ey - head * sin(angle + spread)).roundToInt(), height)
        return listOf(sx, sy, ex, ey, w1x, w1y, ex, ey, w2x, w2y)
    }

    fun captionAnchor(left: Int, top: Int, right: Int, bottom: Int, width: Int, height: Int, pad: Int): Pair<Int, Int> {
        val x = clamp(left, width)
        val belowY = bottom + pad
        val y = if (belowY + pad * 6 < height) clamp(belowY, height) else clamp(top - pad * 5, height)
        return x to y
    }
}
