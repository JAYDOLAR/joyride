package inc.`fun`.joyride

import org.junit.Assert.assertEquals
import org.junit.Test

class GeminiScreenSettingsTest {
    @Test fun invalidSettingsUseBalancedAndStandardDefaults() {
        assertEquals(GeminiLiveModel.GEMINI_4_LIVE, GeminiLiveModel.parse(null))
        assertEquals(GeminiLiveModel.GEMINI_4_LIVE, GeminiLiveModel.parse("unknown"))
        assertEquals(GeminiScreenPace.BALANCED, GeminiScreenPace.parse(null))
        assertEquals(GeminiScreenPace.BALANCED, GeminiScreenPace.parse("unknown"))
        assertEquals(GeminiImageDetail.STANDARD, GeminiImageDetail.parse(null))
        assertEquals(GeminiImageDetail.STANDARD, GeminiImageDetail.parse("unknown"))
    }

    @Test fun savedChoicesCanBeRestored() {
        assertEquals(GeminiLiveModel.GEMINI_3_1_FLASH_LIVE_PREVIEW,
            GeminiLiveModel.parse("GEMINI_3_1_FLASH_LIVE_PREVIEW"))
        assertEquals(GeminiScreenPace.RESPONSIVE, GeminiScreenPace.parse("RESPONSIVE"))
        assertEquals(GeminiImageDetail.HIGH, GeminiImageDetail.parse("HIGH"))
    }
}
