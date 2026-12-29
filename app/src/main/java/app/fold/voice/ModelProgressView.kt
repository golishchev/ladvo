package app.fold.voice

import android.content.Context
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.ProgressBar

/** The same non-blocking card sits above settings and below the permission controls. */
internal class ModelProgressView(context: Context) : LinearLayout(context) {
    private val ui = SettingsDesign(context)
    private val items = ui.column()
    private val rows = mutableMapOf<String, Row>()
    private val detail = ui.label("", 14, ui.muted)
    private val retryButton = ui.label("Повторить", 15, ui.accent)
    var current: List<ModelProgress> = emptyList()
        private set
    val ready get() = current.isNotEmpty() && current.all { it.stage == ModelStage.READY }

    init {
        orientation = VERTICAL
        visibility = GONE
        with(ui) {
            setPadding(0, dp(12), 0, 0)
            val panel = group().apply { setPadding(dp(16), dp(14), dp(16), dp(12)) }
            addView(panel)
            panel.addView(label("Загрузка моделей", 16, ink, true).apply { isAccessibilityHeading = true })
            panel.addView(items)
            detail.setPadding(0, dp(10), 0, 0)
            detail.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            panel.addView(detail)
            retryButton.typeface = medium
            retryButton.minHeight = dp(48)
            retryButton.isFocusable = true
            retryButton.background = ripple(12)
            panel.addView(retryButton)
        }
    }

    fun onRetry(action: () -> Unit) = retryButton.setOnClickListener { action() }

    private inner class Row {
        private val caption = ui.label("", 15)
        private val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)

        init {
            with(ui) {
                caption.typeface = medium
                caption.setPadding(0, dp(10), 0, dp(6))
                items.addView(caption)
                // The label already gives TalkBack the percentage and both sizes.
                bar.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                bar.isIndeterminate = false
                bar.max = 100
                bar.progressDrawable = LayerDrawable(arrayOf(shape(soft, 3),
                    ClipDrawable(shape(accent, 3), Gravity.START, ClipDrawable.HORIZONTAL))).apply {
                    setId(0, android.R.id.background)
                    setId(1, android.R.id.progress)
                }
                items.addView(bar, MATCH_PARENT, dp(6))
            }
        }

        fun update(state: ModelProgress) {
            val size = state.size.coerceAtLeast(0L)
            val done = state.downloaded.coerceIn(0L, size)
            val percent = if (size == 0L) 0 else (done * 100.0 / size).toInt()
            val value = when {
                state.stage == ModelStage.READY -> "${state.model} · Готово"
                size == 0L -> state.model
                else -> {
                    val total = 1 + (size - 1) / MIB
                    val downloaded = if (done == size) total else done / MIB
                    "${state.model} · $percent% · $downloaded из $total МиБ"
                }
            }
            if (caption.text != value) caption.text = value
            bar.progress = percent
            bar.visibility = if (state.stage == ModelStage.READY || size == 0L) GONE else VISIBLE
        }
    }

    fun update(models: List<ModelProgress>) {
        if (current == models) return
        val previous = current
        current = models
        if (models.isEmpty() || ready) {
            visibility = GONE
            return
        }
        visibility = VISIBLE
        if (rows.keys != models.mapTo(mutableSetOf()) { it.model }) {
            items.removeAllViews()
            rows.clear()
        }
        models.forEach { state -> rows.getOrPut(state.model) { Row() }.update(state) }

        // Byte counts change much more often than the status text and retry action.
        if (previous.size == models.size && models.indices.all {
                previous[it].model == models[it].model && previous[it].stage == models[it].stage
            }) return
        val stages = models.groupBy { it.stage }
        val message = buildList {
            fun ready(model: ModelAsset) = stages[ModelStage.READY]?.any { it.model == model.title } == true
            if (ready(GIGA_MODEL) || ready(STREAM_MODEL)) {
                if (models.any { it.model == STREAM_MODEL.title } && !ready(STREAM_MODEL))
                    add("Можно диктовать. До конца загрузки текст появляется после паузы.")
                else add("Можно диктовать.")
                if (!ready(QWEN_MODEL)) add("Правка через Qwen пока недоступна.")
            }
            for ((stage, files) in stages) {
                val names = files.joinToString(" и ") { it.model }
                when (stage) {
                    ModelStage.WAITING -> add("Ждём подключения к интернету.")
                    ModelStage.VERIFYING -> add("Проверяем $names.")
                    ModelStage.RETRY -> add("Повторим загрузку $names автоматически.")
                    ModelStage.NO_SPACE -> add("Не хватает места для $names. Освободите память на устройстве.")
                    ModelStage.FAILED -> add("Не удалось загрузить $names.")
                    else -> Unit
                }
            }
            if (ModelStage.WAITING in stages || ModelStage.DOWNLOADING in stages)
                add("Может использоваться мобильная сеть.")
        }.joinToString(" ")
        if (detail.text != message) detail.text = message
        retryButton.visibility = if (ModelStage.NO_SPACE in stages || ModelStage.FAILED in stages ||
            ModelStage.RETRY in stages) VISIBLE else GONE
    }

    private companion object { const val MIB = 1_048_576L }
}
