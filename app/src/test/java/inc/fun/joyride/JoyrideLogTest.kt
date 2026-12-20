package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.JoyrideLog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JoyrideLogTest {
    @Test fun redactsApiKeysFromLogLines() {
        val line = JoyrideLog.formatLine(
            'I',
            "gemini.connect.fail",
            "key1=AQ.Ab8RN6J4Cx_oAcOVQVthUryfkZP2cwgMdjsQ3 key2=AIzaSyDummyKey1234567890 key3=sk-proj1234567890abcd",
        )
        assertFalse(line.contains("AQ.Ab8RN6J4"))
        assertFalse(line.contains("AIzaSyDummy"))
        assertFalse(line.contains("sk-proj1234"))
        assertTrue(line.contains("<redacted>"))
        assertTrue(line.contains("gemini.connect.fail"))
    }
}
