package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.SkydiveAnnotations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkydiveAnnotationsTest {
    @Test fun normalizesSupportedAndHexColors() {
        assertEquals("red", SkydiveAnnotations.normalizeColor("RED", "blue"))
        assertEquals("#ffd60a", SkydiveAnnotations.normalizeColor("yellow", "blue"))
        assertEquals("#12ab34", SkydiveAnnotations.normalizeColor("#12ab34", "blue"))
        assertEquals("blue", SkydiveAnnotations.normalizeColor("not-a-color", "blue"))
    }

    @Test fun generatesClosedBoxAndEllipseWithinBounds() {
        val box = SkydiveAnnotations.boxPoints(100, 200, 300, 400, 1080, 2400, pad = 10)
        assertEquals(10, box.size)
        assertEquals(box[0], box[8])
        assertEquals(box[1], box[9])
        assertTrue(box.filterIndexed { i, _ -> i % 2 == 0 }.all { it in 0 until 1080 })
        assertTrue(box.filterIndexed { i, _ -> i % 2 == 1 }.all { it in 0 until 2400 })

        val ellipse = SkydiveAnnotations.ellipsePoints(0, 0, 100, 100, 1080, 2400, pad = 12)
        assertTrue(ellipse.size >= 56 && ellipse.size % 2 == 0)
        assertTrue(ellipse.filterIndexed { i, _ -> i % 2 == 0 }.all { it in 0 until 1080 })
        assertTrue(ellipse.filterIndexed { i, _ -> i % 2 == 1 }.all { it in 0 until 2400 })
    }

    @Test fun generatesArrowAndUnderlineSafely() {
        val arrow = SkydiveAnnotations.arrowPoints(100, 100, 500, 500, 1080, 2400)
        assertEquals(10, arrow.size)
        assertTrue(arrow.filterIndexed { i, _ -> i % 2 == 0 }.all { it in 0 until 1080 })
        assertTrue(arrow.filterIndexed { i, _ -> i % 2 == 1 }.all { it in 0 until 2400 })

        val line = SkydiveAnnotations.underlinePoints(50, 300, 250, 1080, 2400, pad = 6)
        assertEquals(listOf(50, 306, 250, 306), line)
    }
}
