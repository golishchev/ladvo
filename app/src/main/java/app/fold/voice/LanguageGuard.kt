package app.fold.voice

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import java.util.concurrent.TimeUnit

private val russian = Regex("[А-Яа-яёЁ]+")
private val latin = Regex("[A-Za-z]+")
private val numbers = Regex("\\d+")
private val negative = Regex("(?i)\\b(не|нет|нельзя|никогда|без|no|not|never|don't|can't)\\b")

// A short acronym or product name doesn't turn Russian speech into English.
internal fun scriptsAllowed(text: String, languages: String): Boolean {
    if (text.isBlank() || text.any { it.isLetter() && it !in 'A'..'Z' && it !in 'a'..'z' &&
            it !in 'А'..'я' && it != 'ё' && it != 'Ё' }) return false
    return when (languages) {
        MIXED -> true
        "en-US" -> !russian.containsMatchIn(text)
        else -> !latin.containsMatchIn(text) || russian.containsMatchIn(text) ||
            text.filter(Char::isLetter).all(Char::isUpperCase)
    }
}

internal fun safeEdit(source: String, edited: String, languages: String): Boolean {
    if (!scriptsAllowed(edited, languages) || edited.length > source.length * 2 + 20) return false
    if (russian.containsMatchIn(source) != russian.containsMatchIn(edited)) return false
    fun parts(s: String, regex: Regex) = regex.findAll(s).map { it.value.lowercase() }.toList()
    if (russian.containsMatchIn(source) && parts(source, latin) != parts(edited, latin)) return false
    if (parts(source, numbers) != parts(edited, numbers)) return false
    return negative.containsMatchIn(source) == negative.containsMatchIn(edited)
}

internal class LanguageGuard(private val languages: String) : AutoCloseable {
    private val detector = LanguageIdentification.getClient(
        LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.85f).build())

    // Run on the phrase worker only. Splitting by alphabet avoids classifying a mixed
    // sentence by its longest fragment. Short snippets are too ambiguous for LangID.
    fun accepts(text: String): Boolean {
        if (!scriptsAllowed(text, languages)) return false
        for ((alphabet, expected) in listOf(russian to "ru", latin to "en")) {
            val words = alphabet.findAll(text).map { it.value }.toList()
            if (words.size < 3 || words.sumOf { it.length } < 14) continue
            val tag = try {
                Tasks.await(detector.identifyLanguage(words.joinToString(" ")), 3, TimeUnit.SECONDS)
            } catch (_: java.util.concurrent.TimeoutException) { "und" }
              catch (_: java.util.concurrent.ExecutionException) { "und" }
            if (tag != "und" && tag != expected) return false
        }
        return true
    }
    override fun close() = detector.close()
}
