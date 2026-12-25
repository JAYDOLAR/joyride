package inc.`fun`.joyride

import android.content.Context

internal class WakeSettings(context: Context) {
    private val prefs = context.getSharedPreferences("wake_settings", Context.MODE_PRIVATE)

    var shutdownPhrase: String
        get() = prefs.getString(KEY_SHUTDOWN, DEFAULT_SHUTDOWN_PHRASE)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_SHUTDOWN_PHRASE
        set(value) { prefs.edit().putString(KEY_SHUTDOWN, value.trim()).apply() }

    companion object {
        const val DEFAULT_SHUTDOWN_PHRASE = "goodbye joy"
        private const val KEY_SHUTDOWN = "shutdown_phrase"
        private val NON_WORD = Regex("""[^\p{L}\p{N}\s]+""")
        private val WHITESPACE = Regex("""\s+""")

        internal fun normalize(text: String): String =
            text.lowercase()
                .replace(NON_WORD, " ")
                .replace(WHITESPACE, " ")
                .trim()

        internal fun isValidPhrase(phrase: String): Boolean =
            normalize(phrase).length in 2..64

        internal fun matchesPhrase(transcript: String, phrase: String): Boolean {
            val target = normalize(phrase)
            if (target.length < 2) return false
            val haystack = " ${normalize(transcript)} "
            return haystack.contains(" $target ")
        }
    }
}
