package app.fold.voice

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import kotlin.math.*

internal enum class BubbleShape(val title: String) {
    CIRCLE("Круг"), SQUARE("Квадрат"), CAPSULE("Капсула");

    fun radius(height: Float) = height * if (this == SQUARE) .24f else .5f
}

internal data class Appearance(val tone: Int, val shape: BubbleShape, val large: Boolean, val left: Boolean) {
    val height get() = if (large) 60 else 48
    val width get() = if (shape == BubbleShape.CAPSULE) height + 24 else height
    companion object {
        const val SHAPE = "bubbleShape"
        val tones = intArrayOf(0xff304fd9.toInt(), 0xff1b1c25.toInt(), 0xffb23836.toInt())
        fun read(p: SharedPreferences): Appearance {
            val name = p.getString(SHAPE, null)
            val shape = BubbleShape.entries.firstOrNull { it.name == name }
                ?: if (p.getBoolean("round", true)) BubbleShape.CIRCLE else BubbleShape.CAPSULE
            return Appearance(tones[p.getInt("bubbleColor", 0).coerceIn(tones.indices)], shape,
                p.getBoolean("large", false), p.getBoolean("left", false))
        }
    }
}

internal class BubbleView(context: Context, private val look: Appearance) : View(context) {
    var drag: ((Float, Float) -> Unit)? = null
    private var x0 = 0f
    private var y0 = 0f
    private var moving = false
    private var tracking = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val hold = Runnable {
        if (tracking && !moving && isShown) {
            tracking = false // Releasing after the menu opens must never toggle the microphone.
            performLongClick()
        }
    }
    fun cancelGesture() {
        tracking = false
        removeCallbacks(hold)
    }
    override fun performClick(): Boolean = super.performClick()
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val move = drag ?: return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelGesture()
                tracking = true
                moving = false
                x0 = event.rawX
                y0 = event.rawY
                if (isLongClickable) postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (tracking) {
                val dx = event.rawX - x0
                val dy = event.rawY - y0
                if (moving || hypot(dx, dy) > slop) {
                    if (!moving) removeCallbacks(hold)
                    moving = true
                    move(dx, dy)
                    x0 = event.rawX
                    y0 = event.rawY
                }
            }
            MotionEvent.ACTION_UP -> if (tracking) {
                cancelGesture()
                if (!moving) {
                    if (isLongClickable && event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout())
                        performLongClick()
                    else performClick()
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelGesture()
        }
        return true
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    var nextStyle: Style? = null
        set(value) {
            if (field == value) return
            field = value
            stateDescription = value?.let { "На одну фразу · ${it.title}" }
            invalidate()
        }

    fun takeStyle(): Style? = nextStyle.also { nextStyle = null }

    var recording = false
        set(value) { field = value; if (value && isAttachedToWindow) pulse.start() else pulse.cancel(); invalidate() }
    var processing = false
        set(value) { field = value; invalidate() }
    var level = 0
    private var phase = 0f
    private val pulse = ValueAnimator.ofFloat(0f, 6.283185f).apply {
        duration = 950
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (recording) pulse.start() }
    override fun onDetachedFromWindow() {
        cancelGesture()
        pulse.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val w = width.toFloat()
        val radius = look.shape.radius(h)
        paint.color = look.tone
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, paint)
        // The graphite button also has to be visible on a dark keyboard.
        if (look.tone == Appearance.tones[1]) {
            val inset = h * .012f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = inset * 2
            paint.color = 0x66ffffff
            canvas.drawRoundRect(inset, inset, w - inset, h - inset, radius - inset, radius - inset, paint)
            paint.style = Paint.Style.FILL
        }
        paint.color = Color.WHITE
        paint.strokeWidth = h * 0.064f
        val center = if (recording) h * 0.65f else w / 2
        for (i in -2..2) {
            val x = center + i * h * 0.116f
            val half = when {
                processing -> h * .045f * (1f + sin(phase + i))
                recording -> h * (.055f + (.08f + .12f * level.coerceIn(0, 100) / 100f) *
                    abs(sin(phase + i * 1.25f)))
                else -> h * (.24f - abs(i) * .085f)
            }
            canvas.drawLine(x, h * .5f - half, x, h * .5f + half, paint)
        }
        if (recording) {
            canvas.drawRoundRect(w - h * .66f, h * .35f, w - h * .36f, h * .65f, h * .06f, h * .06f, paint)
        }
        if (nextStyle != null) {
            val centerX = w - h * .23f
            val centerY = h * .22f
            paint.color = look.tone
            canvas.drawCircle(centerX, centerY, h * .12f, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(centerX, centerY, h * .075f, paint)
        }
    }
}
