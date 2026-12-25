package inc.`fun`.joyride

import android.content.Context

internal enum class GeminiLiveModel(val modelId: String) {
    GEMINI_4_LIVE("gemini-4-live"),
    GEMINI_3_1_FLASH_LIVE_PREVIEW("gemini-3.1-flash-live-preview");

    // Gemini 4 Live defaults tools to NON_BLOCKING. Older 3.1 Live calls are synchronous already.
    val requiresBlockingToolBehavior get() = this == GEMINI_4_LIVE

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: GEMINI_4_LIVE
        fun fromModelId(id: String?) = entries.firstOrNull { it.modelId == id?.trim()?.lowercase() }
    }
}

internal enum class GeminiScreenPace(val intervalMs: Long) {
    BALANCED(1_000L),
    RESPONSIVE(500L);

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: BALANCED
    }
}

internal enum class GeminiImageDetail(val shortEdge: Int, val jpegQuality: Int) {
    STANDARD(540, 75),
    HIGH(720, 85);

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: STANDARD
    }
}

internal enum class GeminiVoice(val voiceName: String?) {
    DEFAULT(null),
    ZEPHYR("Zephyr"),
    PUCK("Puck"),
    CHARON("Charon"),
    KORE("Kore"),
    FENRIR("Fenrir"),
    AOEDE("Aoede"),
    LEDA("Leda"),
    ORUS("Orus");

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: DEFAULT
    }
}

internal enum class GeminiTemperature(val value: Float?) {
    DEFAULT(null),
    FOCUSED(0.3f),
    BALANCED(0.6f),
    CREATIVE(1.0f);

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: DEFAULT
    }
}

internal enum class GeminiVadProfile(
    val lowStart: Boolean,
    val lowEnd: Boolean,
    val prefixPaddingMs: Int,
    val silenceDurationMs: Int,
) {
    LOW_NOISY(lowStart = true, lowEnd = true, prefixPaddingMs = 120, silenceDurationMs = 600),
    BALANCED(lowStart = true, lowEnd = false, prefixPaddingMs = 120, silenceDurationMs = 500),
    FAST_QUIET(lowStart = false, lowEnd = false, prefixPaddingMs = 100, silenceDurationMs = 400);

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: LOW_NOISY
    }
}

internal enum class GeminiMediaResolution(val apiName: String?) {
    DEFAULT(null),
    LOW("MEDIA_RESOLUTION_LOW"),
    MEDIUM("MEDIA_RESOLUTION_MEDIUM"),
    HIGH("MEDIA_RESOLUTION_HIGH");

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: DEFAULT
    }
}

internal enum class GeminiThinkingMode(val minimal: Boolean) {
    MINIMAL(true),
    DEFAULT(false);

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: MINIMAL
    }
}

internal class GeminiScreenSettings(context: Context) {
    private val preferences = context.getSharedPreferences("gemini_screen_settings", Context.MODE_PRIVATE)

    var model: GeminiLiveModel
        get() = GeminiLiveModel.parse(preferences.getString(MODEL_KEY, null))
        set(value) {
            preferences.edit()
                .putString(MODEL_KEY, value.name)
                .putString(MODEL_ID_KEY, value.modelId)
                .apply()
        }

    var selectedModelId: String
        get() {
            val saved = preferences.getString(MODEL_ID_KEY, null)?.trim()?.lowercase()
            return if (GeminiModelCatalog.isValidModelId(saved)) saved!! else model.modelId
        }
        set(value) {
            val normalized = value.trim().lowercase()
            if (!GeminiModelCatalog.isValidModelId(normalized)) return
            val edit = preferences.edit().putString(MODEL_ID_KEY, normalized)
            GeminiLiveModel.fromModelId(normalized)?.let { edit.putString(MODEL_KEY, it.name) }
            edit.apply()
        }

    var cachedModels: List<GeminiModelOption>
        get() = GeminiModelCatalog.deserialize(preferences.getString(CACHED_MODELS_KEY, null))
        set(value) {
            val clean = GeminiModelCatalog.sortAndDedupe(value)
            preferences.edit().putString(CACHED_MODELS_KEY, GeminiModelCatalog.serialize(clean)).apply()
        }

    val availableModels: List<GeminiModelOption>
        get() = cachedModels.ifEmpty { GeminiModelCatalog.DEFAULT_MODELS }

    val selectedModelOption: GeminiModelOption
        get() {
            val id = selectedModelId
            return availableModels.firstOrNull { it.id == id }
                ?: GeminiModelCatalog.DEFAULT_MODELS.firstOrNull { it.id == id }
                ?: GeminiModelOption(id, id)
        }

    val requiresBlockingToolBehavior: Boolean
        get() = GeminiModelCatalog.requiresBlockingTools(selectedModelId)

    var pace: GeminiScreenPace
        get() = GeminiScreenPace.parse(preferences.getString(PACE_KEY, null))
        set(value) { preferences.edit().putString(PACE_KEY, value.name).apply() }

    var imageDetail: GeminiImageDetail
        get() = GeminiImageDetail.parse(preferences.getString(DETAIL_KEY, null))
        set(value) { preferences.edit().putString(DETAIL_KEY, value.name).apply() }

    var voice: GeminiVoice
        get() = GeminiVoice.parse(preferences.getString(VOICE_KEY, null))
        set(value) { preferences.edit().putString(VOICE_KEY, value.name).apply() }

    var temperature: GeminiTemperature
        get() = GeminiTemperature.parse(preferences.getString(TEMPERATURE_KEY, null))
        set(value) { preferences.edit().putString(TEMPERATURE_KEY, value.name).apply() }

    var vadProfile: GeminiVadProfile
        get() = GeminiVadProfile.parse(preferences.getString(VAD_KEY, null))
        set(value) { preferences.edit().putString(VAD_KEY, value.name).apply() }

    var mediaResolution: GeminiMediaResolution
        get() = GeminiMediaResolution.parse(preferences.getString(MEDIA_RES_KEY, null))
        set(value) { preferences.edit().putString(MEDIA_RES_KEY, value.name).apply() }

    var thinkingMode: GeminiThinkingMode
        get() = GeminiThinkingMode.parse(preferences.getString(THINKING_KEY, null))
        set(value) { preferences.edit().putString(THINKING_KEY, value.name).apply() }

    fun resetToDefaults() {
        preferences.edit()
            .putString(MODEL_KEY, GeminiLiveModel.GEMINI_4_LIVE.name)
            .putString(MODEL_ID_KEY, GeminiLiveModel.GEMINI_4_LIVE.modelId)
            .putString(PACE_KEY, GeminiScreenPace.BALANCED.name)
            .putString(DETAIL_KEY, GeminiImageDetail.STANDARD.name)
            .putString(VOICE_KEY, GeminiVoice.DEFAULT.name)
            .putString(TEMPERATURE_KEY, GeminiTemperature.DEFAULT.name)
            .putString(VAD_KEY, GeminiVadProfile.LOW_NOISY.name)
            .putString(MEDIA_RES_KEY, GeminiMediaResolution.DEFAULT.name)
            .putString(THINKING_KEY, GeminiThinkingMode.MINIMAL.name)
            .apply()
    }

    private companion object {
        const val MODEL_KEY = "live_model"
        const val MODEL_ID_KEY = "live_model_id"
        const val CACHED_MODELS_KEY = "cached_models_json"
        const val PACE_KEY = "screen_pace"
        const val DETAIL_KEY = "image_detail"
        const val VOICE_KEY = "voice_name"
        const val TEMPERATURE_KEY = "temperature_preset"
        const val VAD_KEY = "vad_profile"
        const val MEDIA_RES_KEY = "media_resolution"
        const val THINKING_KEY = "thinking_mode"
    }
}
