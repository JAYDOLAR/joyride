package inc.`fun`.joyride

import android.content.Context

internal enum class GeminiLiveModel(val modelId: String) {
    GEMINI_4_LIVE("gemini-4-live"),
    GEMINI_3_1_FLASH_LIVE_PREVIEW("gemini-3.1-flash-live-preview");

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: GEMINI_4_LIVE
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

internal class GeminiScreenSettings(context: Context) {
    private val preferences = context.getSharedPreferences("gemini_screen_settings", Context.MODE_PRIVATE)

    var model: GeminiLiveModel
        get() = GeminiLiveModel.parse(preferences.getString(MODEL_KEY, null))
        set(value) { preferences.edit().putString(MODEL_KEY, value.name).apply() }

    var pace: GeminiScreenPace
        get() = GeminiScreenPace.parse(preferences.getString(PACE_KEY, null))
        set(value) { preferences.edit().putString(PACE_KEY, value.name).apply() }

    var imageDetail: GeminiImageDetail
        get() = GeminiImageDetail.parse(preferences.getString(DETAIL_KEY, null))
        set(value) { preferences.edit().putString(DETAIL_KEY, value.name).apply() }

    private companion object {
        const val MODEL_KEY = "live_model"
        const val PACE_KEY = "screen_pace"
        const val DETAIL_KEY = "image_detail"
    }
}
