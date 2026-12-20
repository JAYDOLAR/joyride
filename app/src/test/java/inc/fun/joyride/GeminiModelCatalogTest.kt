package inc.`fun`.joyride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiModelCatalogTest {
    @Test fun parsesOnlyBidiGenerateContentModels() {
        val sample = """
            {
              "models": [
                {
                  "name": "models/gemini-2.5-flash",
                  "displayName": "Gemini 2.5 Flash",
                  "supportedGenerationMethods": ["generateContent", "countTokens"]
                },
                {
                  "name": "models/gemini-3.1-flash-live-preview",
                  "displayName": "Gemini 3.1 Flash Live Preview",
                  "description": "Preview live model",
                  "supportedGenerationMethods": ["bidiGenerateContent"]
                },
                {
                  "name": "models/gemini-4-live",
                  "displayName": "Gemini 4 Live",
                  "supportedGenerationMethods": ["bidiGenerateContent"]
                },
                {
                  "name": "models/invalid model id!",
                  "displayName": "Bad",
                  "supportedGenerationMethods": ["bidiGenerateContent"]
                }
              ],
              "nextPageToken": "page-2"
            }
        """.trimIndent()
        val (models, next) = GeminiModelCatalog.parseSupportedModels(sample)
        val sorted = GeminiModelCatalog.sortAndDedupe(models)
        assertEquals("page-2", next)
        assertEquals(listOf("gemini-4-live", "gemini-3.1-flash-live-preview"), sorted.map { it.id })
    }

    @Test fun serializesAndDeserializesRoundTrip() {
        val items = listOf(
            GeminiModelOption("gemini-4-live", "Gemini 4 Live", "Primary"),
            GeminiModelOption("gemini-live-test-1", "Gemini Live Test", "Custom"),
        )
        val encoded = GeminiModelCatalog.serialize(items)
        val decoded = GeminiModelCatalog.deserialize(encoded)
        assertEquals(items, decoded)
        assertTrue(GeminiModelCatalog.deserialize("not-json").isEmpty())
    }

    @Test fun detectsBlockingRequirementByModelFamily() {
        assertTrue(GeminiModelCatalog.requiresBlockingTools("gemini-4-live"))
        assertTrue(GeminiModelCatalog.requiresBlockingTools("gemini-4.1-live"))
        assertFalse(GeminiModelCatalog.requiresBlockingTools("gemini-3.1-flash-live-preview"))
        assertFalse(GeminiModelCatalog.requiresBlockingTools("gemini-2.5-flash-native-audio-preview"))
    }
}
