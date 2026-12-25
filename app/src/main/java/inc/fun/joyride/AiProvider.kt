package inc.`fun`.joyride

internal enum class AiProvider {
    OPENAI,
    GEMINI;

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: OPENAI
    }
}
