package app.fold.voice

import android.app.Activity
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView

/** Synthetic snapshots only. No jobs, file transfers, permissions or preference changes. */
internal fun testModelProgressView(screen: Activity, results: Bundle) {
    val mib = 1_048_576L
    val giga = ModelProgress(ModelStage.DOWNLOADING, "GigaAM", 50 * mib, 200 * mib)
    val qwen = ModelProgress(ModelStage.DOWNLOADING, "Qwen", 300 * mib, 600 * mib)
    val initial = DictationAccess(false, ServiceStatus.INACTIVE, showButton = true, microphoneBlocked = false)
    var retries = 0
    val requests = mutableListOf<PermissionAction>()
    val guide = PermissionGuide(screen, firstRun = true, accessibilityOpened = true,
        retryModels = { retries++ }) { requests.add(it) }
    val dialog = guide.show(initial)
    try {
        val root = dialog.requireViewById<ViewGroup>(android.R.id.content)
        fun visible(view: View = root): List<View> = when {
            view.visibility != View.VISIBLE -> emptyList()
            view is ViewGroup -> listOf(view) + (0 until view.childCount).flatMap { visible(view.getChildAt(it)) }
            else -> listOf(view)
        }
        fun labels() = visible().filterIsInstance<TextView>()
        fun label(title: String) = labels().single { it.text == title }
        fun message(part: String) = labels().any { part in it.text }
        fun bars() = visible().filterIsInstance<ProgressBar>()
        fun show(first: ModelProgress, second: ModelProgress) = guide.showModelProgress(listOf(first, second))
        fun bounds(view: View) = Rect().also {
            view.getDrawingRect(it)
            root.offsetDescendantRectToMyCoords(view, it)
        }
        val microphone = label("Разрешить микрофон")
        check(visible().none { it is ModelProgressView })
        show(giga, qwen)
        val card = visible().filterIsInstance<ModelProgressView>().single()
        val tracks = bars()
        check(tracks.map { it.progress } == listOf(25, 50))
        label("GigaAM · 25% · 50 из 200 МиБ")
        label("Qwen · 50% · 300 из 600 МиБ")
        check(message("мобильная сеть") && !message("Повторить"))
        check(!message("Можно диктовать") && retries == 0 && requests.isEmpty())
        show(giga.copy(downloaded = 150 * mib), qwen)
        check(bars() == tracks && tracks.map { it.progress } == listOf(75, 50))
        check(label("Разрешить микрофон") === microphone)
        checkPageWidth(screen, dialog, card) {
            check(bounds(label("Позже")).bottom <= bounds(card).top)
            check(tracks.all { it.width > 0 && it.height > 0 && it.width <= card.width })
        }
        results.putString("parallel_model_progress", "OK")

        guide.update(initial.copy(microphone = true))
        val info = label("Открыть сведения о Ladvo")
        show(giga.copy(stage = ModelStage.WAITING), qwen.copy(stage = ModelStage.WAITING))
        check(message("подключения к интернету") && message("мобильная сеть"))
        check(!message("Повторить") && !message("Wi-Fi"))
        show(giga.copy(stage = ModelStage.VERIFYING, downloaded = giga.size),
            qwen.copy(stage = ModelStage.VERIFYING, downloaded = qwen.size))
        check(message("Проверяем GigaAM и Qwen") && !message("мобильная сеть"))
        check(bars().all { it.progress == 100 })
        val ready = giga.copy(stage = ModelStage.READY, downloaded = giga.size)
        show(ready, qwen)
        label("GigaAM · Готово")
        check(message("Можно диктовать. Правка через Qwen пока недоступна") && bars().single().progress == 50)
        show(giga, qwen.copy(stage = ModelStage.READY))
        check(!message("Можно диктовать") && bars().single().progress == 25)
        val stream = ModelProgress(ModelStage.DOWNLOADING, STREAM_MODEL.title, 120 * mib, 240 * mib)
        guide.showModelProgress(listOf(ready, qwen.copy(stage = ModelStage.READY), stream))
        check(message("после паузы") && !message("Qwen пока недоступна") && bars().single().progress == 50)
        guide.showModelProgress(listOf(giga, qwen, stream.copy(stage = ModelStage.READY)))
        check(message("Можно диктовать") && message("Qwen пока недоступна") && !message("после паузы"))
        check(bars().size == 2)
        guide.showModelProgress(listOf(ready, qwen.copy(stage = ModelStage.READY), stream.copy(stage = ModelStage.READY)))
        check(card.ready && card.visibility == View.GONE)
        results.putString("stream_download_independent", "OK")
        results.putString("model_wait_and_verify", "OK")

        show(giga.copy(stage = ModelStage.RETRY), qwen.copy(stage = ModelStage.NO_SPACE))
        check(message("Повторим загрузку GigaAM автоматически") && message("Не хватает места для Qwen"))
        checkPageWidth(screen, dialog, card) {
            check(bounds(info).bottom <= bounds(card).top)
            check(label("Повторить").height >= SettingsDesign(screen).dp(48))
        }
        check(label("Повторить").performClick() && retries == 1 && requests.isEmpty())
        show(ready, qwen.copy(stage = ModelStage.FAILED))
        check(message("Не удалось загрузить Qwen") && message("Можно диктовать"))
        check(label("Повторить").performClick() && retries == 2)
        show(giga.copy(downloaded = Long.MAX_VALUE / 2, size = Long.MAX_VALUE), qwen.copy(size = 0))
        check(bars().single().progress == 50 && !message("Повторить"))
        show(ready, qwen.copy(stage = ModelStage.READY))
        check(card.ready && card.visibility == View.GONE && !message("Загрузка моделей"))
        check(label("Открыть сведения о Ladvo") === info && requests.isEmpty())
        check(info.performClick() && requests == listOf(PermissionAction.APP_INFO) && retries == 2)
        results.putString("model_retry_and_permissions", "OK")
    } finally {
        dialog.dismiss()
    }
}
