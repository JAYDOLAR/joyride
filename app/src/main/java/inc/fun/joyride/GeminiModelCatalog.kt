package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal data class GeminiModelOption(
    val id: String,
    val displayName: String,
    val description: String = "",
) {
    val requiresBlockingTools get() = GeminiModelCatalog.requiresBlockingTools(id)
}

internal object GeminiModelCatalog {
    private const val MODELS_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val MAX_PAGES = 3
    private const val MAX_RESPONSE_BYTES = 1_048_576
    private val VALID_MODEL_ID = Regex("""^[a-z0-9][a-z0-9._-]{1,95}$""")

    val DEFAULT_MODELS = listOf(
        GeminiModelOption(
            id = GeminiLiveModel.GEMINI_4_LIVE.modelId,
            displayName = "Gemini 4 Live",
            description = "Recommended real-time audio and screen model",
        ),
        GeminiModelOption(
            id = GeminiLiveModel.GEMINI_3_1_FLASH_LIVE_PREVIEW.modelId,
            displayName = "Gemini 3.1 Flash Live Preview",
            description = "Experimental preview model (account access may vary)",
        ),
    )

    fun isValidModelId(id: String?): Boolean =
        id != null && VALID_MODEL_ID.matches(id.trim().lowercase())

    fun requiresBlockingTools(modelId: String): Boolean =
        modelId.trim().lowercase().startsWith("gemini-4")

    internal fun parseSupportedModels(json: String): Pair<List<GeminiModelOption>, String?> {
        val root = JSONObject(json)
        val array = root.optJSONArray("models") ?: return emptyList<GeminiModelOption>() to null
        val models = ArrayList<GeminiModelOption>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val methods = item.optJSONArray("supportedGenerationMethods") ?: continue
            var supportsLive = false
            for (j in 0 until methods.length()) {
                if (methods.optString(j) == "bidiGenerateContent") {
                    supportsLive = true
                    break
                }
            }
            if (!supportsLive) continue
            val rawId = item.optString("name").removePrefix("models/").trim().lowercase()
            if (!isValidModelId(rawId)) continue
            val displayName = item.optString("displayName").trim().ifEmpty { rawId }
            val description = item.optString("description").trim().take(180)
            models.add(GeminiModelOption(rawId, displayName, description))
        }
        val nextToken = root.optString("nextPageToken").trim().takeIf { it.isNotEmpty() }
        return models to nextToken
    }

    internal fun sortAndDedupe(models: List<GeminiModelOption>): List<GeminiModelOption> =
        models.distinctBy { it.id }.sortedWith(
            compareBy<GeminiModelOption> {
                when (it.id) {
                    GeminiLiveModel.GEMINI_4_LIVE.modelId -> 0
                    GeminiLiveModel.GEMINI_3_1_FLASH_LIVE_PREVIEW.modelId -> 1
                    else -> 2
                }
            }.thenBy { it.displayName.lowercase() }.thenBy { it.id }
        )

    fun serialize(models: List<GeminiModelOption>): String {
        val array = JSONArray()
        models.forEach { option ->
            array.put(JSONObject()
                .put("id", option.id)
                .put("displayName", option.displayName)
                .put("description", option.description))
        }
        return array.toString()
    }

    fun deserialize(raw: String?): List<GeminiModelOption> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<GeminiModelOption>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim().lowercase()
                if (!isValidModelId(id)) continue
                val displayName = obj.optString("displayName").trim().ifEmpty { id }
                val description = obj.optString("description").trim().take(180)
                result.add(GeminiModelOption(id, displayName, description))
            }
            sortAndDedupe(result)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun fetchSupportedModels(apiKey: String): List<GeminiModelOption> {
        val collected = ArrayList<GeminiModelOption>()
        var pageToken: String? = null
        var pages = 0
        while (pages < MAX_PAGES) {
            pages++
            val query = buildString {
                append("?pageSize=200")
                if (pageToken != null) {
                    append("&pageToken=")
                    append(URLEncoder.encode(pageToken, Charsets.UTF_8.name()))
                }
            }
            val connection = (URL(MODELS_ENDPOINT + query).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("x-goog-api-key", apiKey)
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    throw IOException("HTTP $code")
                }
                val body = connection.inputStream.buffered().use { input ->
                    val buffer = ByteArray(8_192)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_RESPONSE_BYTES) throw IOException("Response too large")
                        out.write(buffer, 0, read)
                    }
                    out.toString(Charsets.UTF_8.name())
                }
                val (pageModels, next) = parseSupportedModels(body)
                collected.addAll(pageModels)
                pageToken = next
                if (pageToken == null) break
            } finally {
                connection.disconnect()
            }
        }
        return sortAndDedupe(collected)
    }
}
