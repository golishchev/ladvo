package app.fold.voice

import android.view.inputmethod.SurroundingText

/** A deferred partial must never turn into a blind replacement of a user's selection. */
internal fun finalInsertion(around: SurroundingText?, phrase: String, streaming: Boolean): String? {
    if (streaming && (around == null || around.selectionStart != around.selectionEnd ||
            around.selectionStart !in 0..around.text.length)) return null
    val left = around?.text?.getOrNull(minOf(around.selectionStart, around.selectionEnd) - 1)
    val right = around?.text?.getOrNull(maxOf(around.selectionStart, around.selectionEnd))
    return insertion(left, right, phrase)
}

internal fun insertion(left: Char?, right: Char?, phrase: String): String {
    // Do not stack a generated full stop on punctuation already in the field.
    val clean = finishText(phrase.trim(), right != null && right in ".,!?;:")
    if (clean.isEmpty()) return ""
    val prefix = left != null && !left.isWhitespace() && left !in "([«“" &&
        clean.first() !in ".,!?;:)]»"
    val suffix = right != null && !right.isWhitespace() && right !in ".,!?;:)]»”" &&
        clean.last() !in "([«“"
    return (if (prefix) " " else "") + clean + (if (suffix) " " else "")
}
