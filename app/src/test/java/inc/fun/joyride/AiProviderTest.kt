package inc.`fun`.joyride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiProviderTest {
    @Test fun unknownOrAbsentProviderKeepsExistingOpenAiDefault() {
        assertEquals(AiProvider.OPENAI, AiProvider.parse(null))
        assertEquals(AiProvider.OPENAI, AiProvider.parse("unknown"))
        assertEquals(AiProvider.OPENAI, AiProvider.parse("OPENAI"))
    }

    @Test fun geminiCanBeSelectedWithoutReplacingOpenAi() {
        assertEquals(AiProvider.GEMINI, AiProvider.parse("GEMINI"))
        assertEquals(AiProvider.OPENAI, AiProvider.parse("OPENAI"))
    }

    @Test fun apiKeyValidationRejectsEmptyWhitespaceAndControlCharacters() {
        assertFalse(GeminiApiKeyStore.isValid(""))
        assertFalse(GeminiApiKeyStore.isValid("short"))
        assertFalse(GeminiApiKeyStore.isValid("a".repeat(40) + "\n"))
        assertTrue(GeminiApiKeyStore.isValid("a".repeat(40)))
    }
}
