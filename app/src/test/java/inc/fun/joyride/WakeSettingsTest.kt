package inc.`fun`.joyride

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeSettingsTest {
    @Test fun matchesPhraseIgnoresCaseAndPunctuation() {
        assertTrue(WakeSettings.matchesPhrase("Goodbye, Joy.", "goodbye joy"))
        assertTrue(WakeSettings.matchesPhrase("ok   STOP   joy  now", "stop joy"))
    }

    @Test fun matchesPhraseRequiresWordBoundaries() {
        assertFalse(WakeSettings.matchesPhrase("unstoppable joy", "stop"))
        assertFalse(WakeSettings.matchesPhrase("enjoy the ride", "joy"))
        assertTrue(WakeSettings.matchesPhrase("please stop joy now", "stop joy"))
    }

    @Test fun validatesPhraseLength() {
        assertFalse(WakeSettings.isValidPhrase(""))
        assertFalse(WakeSettings.isValidPhrase("a!"))
        assertTrue(WakeSettings.isValidPhrase("goodbye joy"))
        assertTrue(WakeSettings.isValidPhrase("stop listening"))
    }
}
