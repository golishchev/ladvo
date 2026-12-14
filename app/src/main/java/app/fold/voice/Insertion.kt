package app.fold.voice

internal fun insertion(left: Char?, right: Char?, phrase: String): String {
    val clean = phrase.trim()
    if (clean.isEmpty()) return ""
    val prefix = left != null && !left.isWhitespace() && left !in "([«“" &&
        clean.first() !in ".,!?;:)]»"
    val suffix = right != null && !right.isWhitespace() && right !in ".,!?;:)]»”" &&
        clean.last() !in "([«“"
    return (if (prefix) " " else "") + clean + (if (suffix) " " else "")
}
