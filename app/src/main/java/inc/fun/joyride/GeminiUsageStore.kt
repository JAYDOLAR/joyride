package inc.`fun`.joyride

import android.content.Context

internal data class GeminiTokenUsage(
    val modelId: String,
    val promptTokens: Long = 0,
    val responseTokens: Long = 0,
    val toolTokens: Long = 0,
    val thoughtsTokens: Long = 0,
    val totalTokens: Long = 0,
    val completedTurns: Int = 0,
)

internal class GeminiUsageStore(context: Context) {
    private val preferences = context.getSharedPreferences("gemini_usage", Context.MODE_PRIVATE)

    fun lastSession(): GeminiTokenUsage? {
        if (!preferences.getBoolean(HAS_LAST_SESSION, false)) return null
        return GeminiTokenUsage(
            modelId = preferences.getString(MODEL_KEY, "").orEmpty(),
            promptTokens = preferences.getLong(PROMPT_KEY, 0),
            responseTokens = preferences.getLong(RESPONSE_KEY, 0),
            toolTokens = preferences.getLong(TOOL_KEY, 0),
            thoughtsTokens = preferences.getLong(THOUGHTS_KEY, 0),
            totalTokens = preferences.getLong(TOTAL_KEY, 0),
            completedTurns = preferences.getInt(TURNS_KEY, 0),
        )
    }

    fun saveLastSession(usage: GeminiTokenUsage): Boolean =
        preferences.edit()
            .putBoolean(HAS_LAST_SESSION, true)
            .putString(MODEL_KEY, usage.modelId)
            .putLong(PROMPT_KEY, usage.promptTokens)
            .putLong(RESPONSE_KEY, usage.responseTokens)
            .putLong(TOOL_KEY, usage.toolTokens)
            .putLong(THOUGHTS_KEY, usage.thoughtsTokens)
            .putLong(TOTAL_KEY, usage.totalTokens)
            .putInt(TURNS_KEY, usage.completedTurns)
            .commit()

    fun clearLastSession(): Boolean =
        preferences.edit().clear().commit()

    private companion object {
        const val HAS_LAST_SESSION = "has_last_session"
        const val MODEL_KEY = "last_model"
        const val PROMPT_KEY = "prompt_tokens"
        const val RESPONSE_KEY = "response_tokens"
        const val TOOL_KEY = "tool_tokens"
        const val THOUGHTS_KEY = "thoughts_tokens"
        const val TOTAL_KEY = "total_tokens"
        const val TURNS_KEY = "completed_turns"
    }
}
