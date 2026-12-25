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

    @Test fun onlyGemini4NeedsExplicitBlockingToolBehavior() {
        assertEquals(true, GeminiLiveModel.GEMINI_4_LIVE.requiresBlockingToolBehavior)
        assertEquals(false, GeminiLiveModel.GEMINI_3_1_FLASH_LIVE_PREVIEW.requiresBlockingToolBehavior)
    }

    @Test fun modelConfigurationEnumsFallbackAndRestore() {
        assertEquals(GeminiVoice.DEFAULT, GeminiVoice.parse("missing"))
        assertEquals(GeminiVoice.KORE, GeminiVoice.parse("KORE"))
        assertEquals(GeminiTemperature.DEFAULT, GeminiTemperature.parse("bad"))
        assertEquals(GeminiTemperature.FOCUSED, GeminiTemperature.parse("FOCUSED"))
        assertEquals(GeminiVadProfile.LOW_NOISY, GeminiVadProfile.parse(null))
        assertEquals(GeminiVadProfile.FAST_QUIET, GeminiVadProfile.parse("FAST_QUIET"))
        assertEquals(GeminiMediaResolution.DEFAULT, GeminiMediaResolution.parse("nope"))
        assertEquals(GeminiMediaResolution.HIGH, GeminiMediaResolution.parse("HIGH"))
        assertEquals(GeminiThinkingMode.MINIMAL, GeminiThinkingMode.parse(null))
        assertEquals(GeminiThinkingMode.DEFAULT, GeminiThinkingMode.parse("DEFAULT"))
    }
}
