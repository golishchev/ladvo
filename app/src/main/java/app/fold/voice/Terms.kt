package app.fold.voice

import android.content.SharedPreferences
import org.json.JSONArray

/** One non-recursive pass. Phrases such as “гитхаб экшнс” take precedence over “гитхаб”. */
internal class Terms(val entries: List<Pair<String, String>>) {
    companion object {
        private const val INSIDE = """[\p{L}\p{M}\p{N}_-]"""
        private fun whole(pattern: String) = "(?<!$INSIDE)(?:$pattern)(?!$INSIDE)"

        val examples = listOf(
            "гитхаб" to "GitHub", "гитлаб" to "GitLab", "андроид студио" to "Android Studio",
            "джаваскрипт" to "JavaScript", "тайпскрипт" to "TypeScript", "пул реквест" to "pull request",
            "пул-реквест" to "pull request", "код ревью" to "code review",
            "код-ревью" to "code review", "коуд-ревью" to "code review"
        )
        fun read(prefs: SharedPreferences): Terms {
            val json = prefs.getString("terms", null) ?: return Terms(examples)
            val rows = JSONArray(json)
            return Terms(List(rows.length()) { i ->
                val pair = rows.getJSONArray(i)
                pair.getString(0) to pair.getString(1)
            })
        }
    }

    fun save(prefs: SharedPreferences) {
        val rows = JSONArray()
        entries.forEach { (key, value) -> rows.put(JSONArray().put(key).put(value)) }
        prefs.edit().putString("terms", rows.toString()).apply()
    }

    private val values = entries.associate { it.first.lowercase() to it.second }
    private val pattern by lazy {
        val words = values.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        Regex(whole(words), RegexOption.IGNORE_CASE)
    }

    /** Verify the exact spelling of each substitution, including punctuation and repeats. */
    class Prepared(val text: String, private val inserted: List<String> = emptyList()) {
        fun preserves(edited: String): Boolean {
            var offset = 0
            for (term in inserted) {
                val match = Regex(whole(Regex.escape(term))).find(edited, offset) ?: return false
                offset = match.range.last + 1
            }
            return true
        }
    }

    fun prepare(text: String, language: String): Prepared {
        if (language != MIXED || values.isEmpty()) return Prepared(text)
        val inserted = mutableListOf<String>()
        val result = pattern.replace(text) { match ->
            values[match.value.lowercase()]?.also { inserted.add(it) } ?: match.value
        }
        return Prepared(result, inserted)
    }
}
