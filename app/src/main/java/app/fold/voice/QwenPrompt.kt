package app.fold.voice

// The decoder returns only the tokens after the assistant prefix, including their leading space.
internal data class QwenPrompt(val text: String, val prefix: String) {
    fun finish(generated: String): String {
        check(generated.isNotBlank() && "<think>" !in generated && "<|im_" !in generated) {
            "Qwen не завершила правку. Попробуйте более короткий текст."
        }
        return (prefix + generated).trim()
    }
}

private val russianWord = Regex("[А-Яа-яЁё]+")
private val englishLetter = Regex("[a-zA-Z]")

// Starting with the speaker's own words helps a small model edit requests rather than answer them.
private fun opening(text: String, style: Style): String {
    val words = text.split(' ', limit = 4)
    if (words.size < 2 || !russianWord.matches(words[0].removeSuffix(","))) return ""
    val first = words[0]
    val start = when {
        words.size < 3 || !russianWord.matches(words[1]) -> first
        // Let the editor conjugate the verb in "я (не) хотеть ...".
        style == Style.CLEAN && first.equals("я", true) -> {
            val next = if (words[1].equals(first, true)) words[2] else words[1]
            if (next.equals("не", true)) "$first не" else first
        }
        // Preserve the verb in a negated request such as "Олег не отменяй".
        words.size == 4 && russianWord.matches(words[2]) && words[1].equals("не", true) ->
            "$first ${words[1]} ${words[2]}"
        words.size == 4 && russianWord.matches(words[2]) && first.equals(words[1], true) ->
            "$first ${words[2]}"
        first.equals("ну", true) -> words[1]
        // A one-word bullet can make the decoder put every word on its own line.
        style == Style.NOTES || first.equals("не", true) || first.length == 1 -> "$first ${words[1]}"
        else -> first
    }
    return start.replaceFirstChar { it.uppercaseChar() }
}

internal fun qwenPrompt(
    selection: StyleSelection, language: String, input: String,
    punctuationOnly: Boolean = false, markers: List<String> = emptyList()
): QwenPrompt {
    val style = selection.style
    val custom = style == Style.CUSTOM
    val list = style == Style.NOTES && !punctuationOnly
    // A language pair describes allowed input. Asking this model for both languages invites translation.
    val english = language == "en-US" ||
        (language == MIXED && !russianWord.containsMatchIn(input) && englishLetter.containsMatchIn(input))
    val system = when {
        punctuationOnly && english -> "Correct punctuation only. Keep all words in order. Return only the text."
        punctuationOnly -> "Исправь только пунктуацию. Не переводи. Оставь все слова на исходных языках. Верни только текст."
        custom -> instruction(style, selection.custom, language)
        english -> "Edit the speaker's English text. Keep the facts, speaker, tense and negations. Return only the edit."
        style == Style.CLEAN -> "Ты редактор русского текста. Проверь окончания слов и формы глаголов. " +
            "Сохрани смысл, лица, время и наклонение глаголов. Выведи только готовый текст."
        list -> "Ты редактор. Верни только маркированный список на русском языке."
        else -> "Ты редактор русского текста. Не отвечай собеседнику. Сохрани смысл, лица и время глаголов. Выведи только готовый текст."
    }
    val task = if (punctuationOnly) "" else when (style) {
        Style.CLEAN -> if (english) "Fix punctuation and capitalization. Remove filler words and accidental repetitions."
            else "Расставь знаки препинания. Убери повторы и слова-паразиты. Остальные слова сохрани."
        Style.BUSINESS -> if (english) "Use a professional tone without changing who did what. Do not turn suggestions into decisions."
            else "Переформулируй в деловом стиле. Оставь просьбы просьбами, предложения предложениями. Не меняй факты."
        Style.CASUAL -> if (english) "Use natural, friendly language. Keep the details and do not add emojis."
            else "Замени официальные обороты простыми разговорными словами. Сохрани все детали."
        Style.MESSAGE -> if (english) "Shorten this chat message. Keep all requests, facts and conditions."
            else "Уложи всё в короткое сообщение, сохрани все действия и сроки."
        Style.NOTES -> if (english) "Use a dash for each action on a separate line. Keep the original wording."
            else "Раздели текст на список. Каждое действие на отдельной строке с тире. Сохрани слова и смысл текста."
        Style.CUSTOM -> ""
    }
    val rules = if (markers.isEmpty()) system else "Никогда не меняй метки ${markers.joinToString()}. $system"
    val request = when {
        task.isEmpty() -> input
        !english && markers.isEmpty() && style == Style.CASUAL -> "$task\n\nТекст:\n$input"
        !english && list -> "$task\n\nФраза:\n$input"
        else -> "$task\n\n$input"
    }
    val start = if (english || custom || punctuationOnly) "" else opening(input, style)
    val prefix = if (list) "- $start".trimEnd() else start
    fun plain(s: String) = s.replace("<|", "< |")
    val chat = "<|im_start|>system\n${plain(rules)}<|im_end|>\n" +
        "<|im_start|>user\n${plain(request)}<|im_end|>\n" +
        "<|im_start|>assistant\n<think>\n\n</think>\n\n$prefix"
    return QwenPrompt(chat, prefix)
}

private val word = Regex("[А-Яа-яЁёA-Za-z0-9]+")
private val relativeDays = setOf("позавчера", "вчера", "сегодня", "завтра", "послезавтра", "yesterday", "today", "tomorrow")
private val repeatedDay = Regex(
    """(?<!\S)(${relativeDays.filter(russianWord::matches).joinToString("|")}) +\1(?=[\s.,!?]|$)""",
    RegexOption.IGNORE_CASE
)

internal fun keepsQwenDetails(source: String, edited: String, style: Style, punctuationOnly: Boolean): Boolean {
    if (style == Style.CUSTOM && !punctuationOnly) return true
    fun words(text: String) = word.findAll(text).map { it.value.lowercase() }.toList()
    val before = words(source)
    val after = words(edited)
    // With two explicit subjects the small model can swap who performs a task.
    val twoSubjects = before.any { it == "я" || it == "мы" || it == "i" || it == "we" } &&
        before.any { it == "ты" || it == "вы" || it == "you" }
    if (punctuationOnly || twoSubjects) return before == after
    // Losing a day or turning "без меня" into "без вас" changes the instruction.
    fun details(tokens: List<String>) = tokens.filterIndexed { i, token ->
        token in relativeDays || tokens.getOrNull(i - 1) == "без" || tokens.getOrNull(i - 1) == "without"
    }
    if (details(before) == details(after)) return true
    // Accept "завтра завтра" → "завтра" only if every other word stays in place.
    return style == Style.CLEAN && words(repeatedDay.replace(source, "$1")) == after
}
