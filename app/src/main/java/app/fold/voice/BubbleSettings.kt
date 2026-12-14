package app.fold.voice

import android.Manifest.permission.RECORD_AUDIO
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

internal fun Activity.showBubbleSettings(changed: () -> Unit) =
    showBubbleSettings(getSharedPreferences("options", Context.MODE_PRIVATE), changed)

internal fun Activity.showBubbleSettings(prefs: SharedPreferences, changed: () -> Unit): Dialog {
    val host = this
    val panel = Dialog(this, R.style.LadvoTheme)
    val ui = SettingsDesign(this)
    with(ui) {
        fun row() = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
        fun spaced() = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) }
        val first = pane(bottom = 12)
        val controls = pane(bottom = 12)
        val preview = row().apply {
            setPadding(dp(18), dp(12), dp(18), dp(12))
            minimumHeight = dp(92)
        }
        var playing = false
        fun render() {
            val look = Appearance.read(prefs)
            val button = BubbleView(host, look).apply {
                recording = playing
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val copy = column().apply {
                addView(label(if (playing) "Остановить" else "Посмотреть анимацию", 16, ink, true))
                addView(label("Без микрофона", 14, muted).apply { setPadding(0, dp(4), 0, 0) })
            }
            preview.removeAllViews()
            preview.addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (look.left) leftMargin = dp(14) else rightMargin = dp(14)
            })
            preview.addView(button, if (look.left) 0 else 1,
                LinearLayout.LayoutParams(if (playing) (dp(look.height) * 2.1f).toInt() else dp(look.width),
                    dp(look.height)))
        }
        first.addView(group().apply {
            background = shape(soft, 18)
            foreground = ripple(18)
            addView(preview)
            addView(KeyboardStrip(host, ui), MATCH_PARENT, dp(34))
            isFocusable = true
            setOnClickListener { playing = !playing; render() }
        })
        render()

        val ready = BubbleService.connection.value
        val authorized = checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED
        first.addView(group().apply {
            setPadding(dp(16), 0, dp(16), 0)
            if (authorized && ready) {
                addView(Switch(host).apply {
                    styleSwitch(this)
                    text = "Показывать над клавиатурой"
                    textSize = 16f
                    setTextColor(ink)
                    minHeight = dp(60)
                    switchPadding = dp(10)
                    isChecked = prefs.getBoolean("bubbleEnabled", true)
                    setOnCheckedChangeListener { _, state ->
                        prefs.edit().putBoolean("bubbleEnabled", state).apply()
                        changed()
                    }
                })
            } else {
                val hint = if (authorized)
                    "Чтобы вставлять текст, включите «Ladvo · Flow Bubble» в разделе «Установленные приложения»."
                else "Для диктовки над клавиатурой нужен доступ к микрофону."
                addView(label(hint, 14, muted).apply { setPadding(0, dp(14), 0, 0) })
                addView(label(if (authorized) "Открыть специальные возможности" else "Разрешить микрофон",
                    15, accent, true).apply {
                    minHeight = dp(48)
                    gravity = Gravity.CENTER_VERTICAL
                    background = ripple(10)
                    setOnClickListener {
                        panel.dismiss()
                        if (authorized) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        else requestPermissions(arrayOf(RECORD_AUDIO), 43)
                    }
                })
            }
        }, spaced())

        fun update(edit: SharedPreferences.Editor.() -> Unit) {
            prefs.edit().apply(edit).apply()
            render()
            changed()
        }

        fun LinearLayout.setting(title: String, choices: View) {
            addView(label(title, 16, ink, true).apply {
                isAccessibilityHeading = true
                setPadding(dp(16), dp(15), dp(16), dp(10))
            })
            addView(choices, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(dp(12), 0, dp(12), dp(12))
            })
        }
        val current = Appearance.read(prefs)
        first.addView(group().apply {
            val shapes = BubbleShape.entries
            val choices = segments(shapes.map { it.title }, shapes.indexOf(current.shape), 14,
                paint = { index, tint ->
                    val silhouette = shapes[index]
                    if (silhouette == BubbleShape.SQUARE) contentDescription = "Скруглённый квадрат"
                    val icon = shape(tint, 0).apply {
                        setSize(dp(if (silhouette == BubbleShape.CAPSULE) 32 else 21), dp(21))
                        cornerRadius = silhouette.radius(dp(21).toFloat())
                    }
                    if (stackSegments) setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
                    else setCompoundDrawablesWithIntrinsicBounds(null, icon, null, null)
                }) { index -> update { putString(Appearance.SHAPE, shapes[index].name) } }
            setting("Форма", choices)
        }, spaced())
        controls.addView(group().apply {
            val colors = RadioGroup(host).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            listOf("Синий", "Графит", "Коралл").forEachIndexed { index, name ->
                val tone = Appearance.tones[index]
                colors.addView(RadioButton(host).apply {
                    id = View.generateViewId()
                    isSaveEnabled = false
                    buttonDrawable = null
                    background = ripple(24)
                    foreground = ui.swatch(host, tone)
                    contentDescription = name
                    isChecked = tone == current.tone
                }, dp(48), dp(48))
            }
            colors.setOnCheckedChangeListener { _, id ->
                update { putInt("bubbleColor", colors.indexOfChild(colors.findViewById(id))) }
            }
            addView(row().apply {
                minimumHeight = dp(64)
                setPadding(dp(16), 0, dp(10), 0)
                addView(label("Цвет", 16, ink, true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(colors)
            })
            addDivider(this)
            setting("Размер", segments(listOf("Обычный", "Крупный"), if (current.large) 1 else 0) {
                update { putBoolean("large", it == 1) }
            })
        })
        controls.addView(group().apply {
            setting("Исходное положение", segments(listOf("Слева", "Справа"), if (current.left) 0 else 1) {
                BubblePosition(host, prefs).reset()
                update { putBoolean("left", it == 0) }
            })
            addDivider(this)
            addView(label("Сбросить положение на обоих экранах", 15, accent).apply {
                minHeight = dp(52)
                setPadding(dp(16), dp(6), dp(16), dp(6))
                gravity = Gravity.CENTER_VERTICAL
                background = ripple(0)
                setOnClickListener {
                    BubblePosition(host, prefs).reset()
                    Toast.makeText(host, "Положение сброшено", Toast.LENGTH_SHORT).show()
                }
            })
        }, spaced())
        controls.addView(label("Перетащите кнопку в удобное место над клавиатурой. Положение сохраняется отдельно для каждого экрана.", 14, muted).apply {
            setPadding(dp(8), dp(12), dp(8), dp(8))
        })

        val header = settingsHeader("Плавающая кнопка", panel::dismiss).apply {
            setPadding(pagePadding, 0, pagePadding, 0)
        }
        val page = Workspace(host, header, first, controls).apply { setBackgroundColor(ui.background) }
        val scope = MainScope()
        panel.setContentView(page)
        panel.setOnDismissListener { scope.cancel(); changed() }
        panel.show()
        panel.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        page.observe(scope)
    }
    return panel
}

/** Two rows of keycaps put the interactive example in context without invoking a real IME. */
private class KeyboardStrip(context: Context, ui: SettingsDesign) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ui.surface }
    private val gap = ui.dp(4).toFloat()

    override fun onDraw(canvas: Canvas) {
        val step = (width - 5 * gap) / 10
        for (row in 0..1) {
            val top = row * 6 * gap
            for (key in 0 until 10 - row) {
                val left = 3 * gap + (key + row * .5f) * step
                canvas.drawRoundRect(left, top, left + step - gap, top + 5 * gap, gap, gap, paint)
            }
        }
    }
}

private fun SettingsDesign.swatch(context: Context, tone: Int): LayerDrawable {
    val disk = shape(tone, 15).apply {
        if (tone == Appearance.tones[1]) setStroke(dp(1), muted)
    }
    val ring = shape(Color.TRANSPARENT, 20).apply { setStroke(dp(2), accent) }
    val check = requireNotNull(context.getDrawable(R.drawable.checkmark)).mutate().apply { setTint(onFill) }
    val selected = LayerDrawable(arrayOf(InsetDrawable(ring, dp(4)), InsetDrawable(check, dp(14)))).apply {
        paddingMode = LayerDrawable.PADDING_MODE_STACK
    }
    val marker = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_checked), selected) }
    return LayerDrawable(arrayOf<Drawable>(InsetDrawable(disk, dp(9)), marker)).apply {
        paddingMode = LayerDrawable.PADDING_MODE_STACK
    }
}
