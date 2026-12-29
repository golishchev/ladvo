package app.fold.voice

import android.view.inputmethod.SurroundingText

/**
 * One temporary transcription in the active editor. We remember only our insertion,
 * its absolute UTF-16 offset and the two adjacent characters used for spacing.
 * Android's accessibility IME has no composing range or atomic replace operation.
 */
internal class InlineDraft(
    private val read: (before: Int) -> SurroundingText?,
    private val select: (start: Int, end: Int) -> Unit,
    private val write: (String) -> Unit,
    private val onIssue: (Issue) -> Unit
) {
    enum class Issue { INCOMPLETE, UNCONFIRMED }
    private enum class State { ACTIVE, DEFERRED, EDITED, STOPPED }

    private data class Span(val start: Int, val left: Char?, val right: Char?, val text: String) {
        fun matches(snapshot: SurroundingText?, selected: Boolean): Boolean {
            if (snapshot == null || snapshot.offset < 0) return false
            val from = start - snapshot.offset
            val end = from + text.length
            if (from < 0 || end > snapshot.text.length) return false
            if (minOf(snapshot.selectionStart, snapshot.selectionEnd) != (if (selected) from else end) ||
                maxOf(snapshot.selectionStart, snapshot.selectionEnd) != end) return false
            return snapshot.text.regionMatches(from, text, 0, text.length) &&
                snapshot.text.getOrNull(from - 1) == left && snapshot.text.getOrNull(end) == right
        }
    }

    private var owned: Span? = null
    private var state = State.ACTIVE
    private var fullTranscript = false

    fun update(phrase: String, complete: Boolean = false) {
        if (state != State.ACTIVE || phrase.isBlank()) return
        val old = owned
        if (old != null) {
            replace(old, insertion(old.left, old.right, phrase))
            if (complete) fullTranscript = true
            return
        }
        val view = read(1)
        if (view == null || view.offset < 0 || view.selectionStart != view.selectionEnd ||
            view.selectionStart !in 0..view.text.length || (view.offset > 0 && view.selectionStart == 0)) {
            // No reliable anchor, or a selection we must not destroy with a partial.
            state = State.DEFERRED
            return
        }
        val cursor = view.selectionStart
        val left = view.text.getOrNull(cursor - 1)
        val right = view.text.getOrNull(cursor)
        val text = insertion(left, right, phrase)
        val span = Span(view.offset + cursor, left, right, text)
        write(text)
        verify(span)
        fullTranscript = complete
    }

    // Both commitText and setSelection are void. A length filter, a rejected commit
    // or a vanished selection must never turn the next phrase into a blind replacement.
    private fun verify(expected: Span) {
        if (expected.matches(read(expected.text.length + 1), selected = false)) owned = expected
        else stop()
    }

    private fun stop() {
        state = State.STOPPED
        val old = owned
        if (old != null && old.matches(read(1), selected = true)) {
            val end = old.start + old.text.length
            select(end, end)
        }
        owned = null
        onIssue(Issue.UNCONFIRMED)
    }

    private fun replace(old: Span, next: String) {
        if (old.text == next) return
        val current = read(old.text.length + 1)
        if (current == null || current.offset < 0) return stop()
        if (!old.matches(current, selected = false)) {
            // A manual correction or cursor move takes priority for this utterance.
            state = State.EDITED
            if (!fullTranscript && next.isNotEmpty() &&
                next.filter(Char::isLetterOrDigit) != old.text.filter(Char::isLetterOrDigit)) {
                onIssue(Issue.INCOMPLETE)
            }
            return
        }
        if (next.startsWith(old.text)) {
            write(next.substring(old.text.length))
        } else {
            select(old.start, old.start + old.text.length)
            if (!old.matches(read(1), selected = true)) return stop()
            write(next)
        }
        verify(old.copy(text = next))
    }

    /** False requests a normal, one-shot commit. Never reinsert after manual edits. */
    fun finish(phrase: String): Boolean {
        val old = owned
        if (state == State.ACTIVE && old != null) replace(old, insertion(old.left, old.right, phrase))
        if (state == State.STOPPED) return true
        owned = null
        state = State.ACTIVE
        fullTranscript = false
        return old != null
    }

    fun discard() { finish("") }
}
