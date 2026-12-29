package app.fold.voice

import android.app.Activity
import android.app.Dialog
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Insets
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.text.InputType.*
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.RadioButton
import android.widget.Switch
import kotlin.math.roundToInt

// Measure both windows with the same insets, independent of the emulator's orientation.
internal fun View.atWindow(w: Int, h: Int) {
    val density = resources.displayMetrics.density
    fun px(dp: Int) = (dp * density).roundToInt()
    fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(px(dp), View.MeasureSpec.EXACTLY)
    // An empty Builder produces consumed insets that stop at the dialog's content parent.
    val insets = WindowInsets.Builder()
        .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, px(24), 0, 0))
    if (w == 840) insets.setInsets(WindowInsets.Type.displayCutout(), Insets.of(px(52), 0, 0, 0))
    if (h == 752) insets.setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, px(300)))
    dispatchApplyWindowInsets(insets.build())
    requestLayout()
    measure(exact(w), exact(h))
    layout(0, 0, measuredWidth, measuredHeight)
}

internal fun Workspace.cardEdges(): Pair<Int, Int> {
    val start = findViewById<ViewGroup>(R.id.dictation_scroll)
    val end = findViewById<ViewGroup>(R.id.models_scroll)
    return start.left + start.getChildAt(0).paddingLeft to end.right - end.getChildAt(0).paddingRight
}

internal fun checkPageWidth(screen: Activity, dialog: Dialog, card: View, checkRows: () -> Unit = {}) {
    val home = screen.findViewById<Workspace>(R.id.settings_scroll)
    val root = dialog.requireViewById<ViewGroup>(android.R.id.content)
    for ((w, h) in listOf(320 to 800, 835 to 752, 752 to 835, 840 to 360, 1280 to 800)) {
        home.atWindow(w, h)
        root.atWindow(w, h)
        val bounds = Rect()
        card.getDrawingRect(bounds)
        root.offsetDescendantRectToMyCoords(card, bounds)
        check((bounds.left to bounds.right) == home.cardEdges()) {
            "Card at ${w}x$h: $bounds, home edges ${home.cardEdges()}"
        }
        checkRows()
    }
}

/** Exercises the production view hierarchy at different window sizes, without
 * altering system display, microphone or fold settings. */
class LayoutProbe : Instrumentation() {
    private var pipeline = false
    private var streaming = false
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        streaming = arguments?.getString("streaming") == "true"
        pipeline = arguments?.getString("pipeline") == "true"
        start()
    }
    override fun onStart() {
        val intent = Intent(Intent.ACTION_MAIN)
            .setClass(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val screen = startActivitySync(intent)
        val results = Bundle()
        runOnMainSync {
            try {
                testInlineDraft(screen, results)
                val root = screen.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as Workspace
                val density = root.resources.displayMetrics.density
                fun descendants(v: View): List<View> = if (v is ViewGroup)
                    (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else listOf(v)
                val widgets = descendants(root)
                val labels = widgets.filterIsInstance<TextView>().map { it.text.toString() }
                check(widgets.none { it is EditText })
                check(labels.containsAll(listOf("Ladvo", "Разрешения", "Обновления", "Длина паузы", "Не выключать экран",
                    "Короткая вибрация", "Плавающая кнопка", "Язык диктовки", "Стиль и пунктуация",
                    "Словарь", "Распознавание речи", "Обработка текста", "OpenAI · ключ и модель")))
                val radios = widgets.filterIsInstance<RadioButton>()
                val pause = radios.filter { '\n' in it.text }
                check(pause.size == 3 && pause.count { it.isChecked } == 1)
                check(pause.map { it.text.toString().substringBefore('\n') } == listOf("1 с", "2 с", "3 с"))
                val theme = radios - pause.toSet()
                check(theme.map { it.text.toString() } == AppTheme.entries.map { it.title })
                val prefs = screen.getSharedPreferences("options", android.content.Context.MODE_PRIVATE)
                check(theme.single { it.isChecked }.text == AppTheme.read(prefs).title)
                val mixed = SpeechOptions.read(prefs).language == MIXED
                fun visible(v: View): Boolean = v.visibility == View.VISIBLE &&
                    ((v.parent as? View)?.let { visible(it) } ?: true)
                val recognition = widgets.filterIsInstance<TextView>().single { it.text == "Распознавание речи" }
                check(visible(recognition) != mixed)
                if (mixed) check(labels.any { it.startsWith("Русский и английский\nGigaAM") })
                val insertMode = widgets.filterIsInstance<TextView>().single { it.text == "Вставка текста" }
                val options = SpeechOptions.read(prefs)
                check(visible(insertMode) == (options.voice == Voice.GIGA))
                check((if (options.streaming) "Сразу в поле" else "После паузы") in labels)
                results.putString("theme_and_language", "OK")
                testAppearance(screen, results)
                check(widgets.filterIsInstance<Switch>().size == 2)
                val action = Intent(Intent.ACTION_PROCESS_TEXT)
                    .setPackage(targetContext.packageName).setType("text/plain")
                check(action.resolveActivity(targetContext.packageManager) == null)
                results.putString("settings_only", "OK")
                testCaptureFeedback(targetContext, results)
                testPauseOptions(targetContext, results)
                testStyles(results)
                testStyleEdits(screen, results)
                testModelCatalog(results)
                testVoiceConsent(screen, results)
                testUpdateDownload(results)
                testModelProgressView(screen, results)
                testUpdates(screen, results)
                testPermissionGuide(screen, results)
                testBubbleSettings(screen, results)
                testBubbleStyles(screen, results)
                val bar = screen.settingsHeader("Словарь", {})
                check(bar.getChildAt(0) == bar.backButton && bar.backButton.contentDescription == "Назад")
                check(bar.backButton.drawable != null && bar.titleLabel.text == "Словарь")
                results.putString("nav_back", "OK")
                val panes = root.getChildAt(0) as ViewGroup
                val first = panes.getChildAt(0)
                val controls = panes.getChildAt(1)
                for ((w, h) in listOf(360 to 840, 320 to 480, 752 to 835, 835 to 752,
                                      752 to 835, 640 to 610, 960 to 540, 840 to 360, 360 to 840)) {
                    root.atWindow(w, h)
                    if (w < 600) check(first.bottom <= controls.top)
                    else check(first.right <= controls.left)
                    check(controls.width > 0 && controls.right <= root.width)
                    check(panes.getChildAt(2).bottom <= first.top)
                    if (w == 835) {
                        // The inner camera extends 104 px at 3x density. Either edge can hold it.
                        val (start, end) = root.cardEdges()
                        check(minOf(start, root.width - end) >= 40 * density) { "Camera clearance: $start / $end px" }
                        check(panes.getChildAt(2).left == first.left)
                        check(first.right == root.width / 2 && controls.left == first.right)
                        results.putString("inner_camera_edges", "OK")
                    }
                    if (w == 640) check(minOf(first.width, controls.width) >= (300 * density).toInt())
                    check(pause.all { it.width >= 48 * density && it.height >= 48 * density })
                    results.putString("window_${w}x$h", "OK")
                }
                check(chooseLayout(599, 820, 1f, null).layout == Layout.COVER)
                check(chooseLayout(600, 820, 1f, null).layout == Layout.BOOK)
                val flex = Split(Layout.TABLETOP, 320, 335)
                val book = Split(Layout.BOOK, 369, 371)
                check(chooseLayout(780, 700, 1f, flex) == flex)
                check(chooseLayout(780, 700, 1f, book) == book)
                check(chooseLayout(320, 310, 1f, flex).layout == Layout.COVER)
                results.putString("postures", "OK")
                for ((source, expected) in listOf(
                    "Да." to "Да", "Два. Три." to "Два. Три", "Да?" to "Да?",
                    "Да!" to "Да!", "… " to "… ", "Нет..." to "Нет...",
                    "«Готово.»" to "«Готово»", "Привет.  " to "Привет  ", "" to ""
                )) {
                    check(finishText(source, true) == expected)
                    check(finishText(source, false) == source)
                }
                for (mode in listOf(Style.CASUAL, Style.BUSINESS)) {
                    check(instruction(mode, "").contains(mode.instruction))
                }
                results.putString("styles_and_period", "OK")
                val target = EditorInfo().apply { packageName = "example"; inputType = TYPE_CLASS_TEXT }
                check(eligible(target))
                val original = InputTarget(target)
                check(original.matches(target))
                target.fieldId = 1
                check(!original.matches(target))
                target.fieldId = 0
                target.packageName = "other"
                check(!original.matches(target))
                target.packageName = "example"
                check(insertion(null, 'П', "Привет") == "Привет ")
                check(insertion('я', 'А', "Тест") == " Тест ")
                check(insertion(' ', ',', "Слово") == "Слово")
                check(insertion('«', '»', "Пример") == "Пример")
                results.putString("bubble_target_and_spacing", "OK")
                val terms = Terms(Terms.examples + listOf(
                    "гитхаб экшнс" to "GitHub Actions", "api" to "интерфейс",
                    "плюс" to "C++", "эйпиай" to "API", "c++" to "язык"
                ))
                check(terms.prepare("Гитхаб экшнс и ГИТХАБ", MIXED).text == "GitHub Actions и GitHub")
                check(terms.prepare("в гитхабе, не-гитхаб и my_гитхаб", MIXED).text ==
                    "в гитхабе, не-гитхаб и my_гитхаб")
                check(terms.prepare("Гитхаб", "ru-RU").text == "Гитхаб")
                check(terms.prepare("Эйпиай, плюс и C++!", MIXED).text == "API, C++ и язык!")
                check(Terms(emptyList()).prepare("код-ревью", MIXED).text == "код-ревью")
                check(terms.prepare("Коуд-ревью завтра.", MIXED).text == "code review завтра.")
                check(terms.prepare("код-ревье, коуд  ревью, коуд-ревьюер", MIXED).text ==
                    "код-ревье, коуд  ревью, коуд-ревьюер")
                val prepared = terms.prepare("Гитхаб, плюс и гитхаб.", MIXED)
                check(prepared.preserves("GitHub, C++ и GitHub!"))
                check(!prepared.preserves("Github, C++ и GitHub!"))
                check(!prepared.preserves("GitHub, C и GitHub!"))
                check(!prepared.preserves("GitHub, C++ и GitHubActions!"))
                check(!prepared.preserves("GitHub и C++!"))
                check(terms.prepare("Гитхаб", "ru-RU").preserves("Другая фраза"))
                results.putString("terms", "OK")
                for (variant in listOf(TYPE_TEXT_VARIATION_PASSWORD, TYPE_TEXT_VARIATION_WEB_PASSWORD,
                        TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) {
                    target.inputType = TYPE_CLASS_TEXT or variant
                    check(!eligible(target))
                    check(!original.matches(target))
                }
                target.inputType = TYPE_CLASS_NUMBER or TYPE_NUMBER_VARIATION_PASSWORD
                check(!eligible(target))
                target.inputType = TYPE_CLASS_TEXT
                target.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                check(!eligible(target))
                check(!eligible(null))
                results.putString("private_fields", "OK")
            } catch (e: Throwable) {
                results.putString("failure", e.stackTraceToString().take(420))
            }
        }
        if (!results.containsKey("failure")) {
            try {
                testTermsScreen(screen, results)
                testOpenAiSettings(screen, results)
                results.putString("matching_page_widths", "OK")
                testOpenAiKey(targetContext, results)
                testModelDownloads(targetContext, results)
                testCloud(targetContext, results)
                if (pipeline) testPipeline(targetContext, results)
                if (streaming) testStreaming(targetContext, results)
            }
            catch (e: Throwable) { results.putString("failure", e.stackTraceToString().take(800)) }
        }
        runOnMainSync { screen.finishAndRemoveTask() }
        finish(if (results.containsKey("failure")) 1 else 0, results)
    }
}
