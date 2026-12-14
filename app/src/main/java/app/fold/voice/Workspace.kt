package app.fold.voice

import android.app.Activity
import android.graphics.Insets
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ScrollView
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal enum class Layout { COVER, BOOK, TABLETOP }
internal data class Split(val layout: Layout, val start: Int, val end: Int)

internal fun chooseLayout(width: Int, height: Int, dp: Float, hinge: Split?): Split {
    if (hinge != null) {
        val size = if (hinge.layout == Layout.BOOK) width else height
        if (hinge.start > 0 && hinge.end < size) return hinge
    }
    return if (width >= 600 * dp) Split(Layout.BOOK, width / 2, width / 2)
        else Split(Layout.COVER, 0, 0)
}

// Use the same outer bounds for a single settings page and both home columns together.
internal fun settingsInsets(
    fullWidth: Int, fullHeight: Int, density: Float, safe: Insets, hasHinge: Boolean = false
): Insets {
    val width = fullWidth - safe.left - safe.right
    val margin = if (hasHinge) 0 else ((width - (1080 * density).toInt()) / 2).coerceAtLeast(0)
    // Fold8 can omit its inner camera from the cutout. Account for either rotation
    // without adding to existing insets or narrowing a 600 dp layout further.
    val camera = if (fullWidth > fullHeight && fullHeight >= 600 * density) {
        minOf((28 * density).toInt(), ((width - 600 * density) / 2).toInt().coerceAtLeast(0))
    } else 0
    return Insets.of(maxOf(safe.left + margin, camera), safe.top,
        maxOf(safe.right + margin, camera), safe.bottom)
}

// One scrolling list on the cover. The two halves scroll independently around a hinge.
internal class Workspace(
    private val host: Activity, private val heading: View, first: View, second: View
) : ScrollView(host) {
    private var inset = Insets.NONE
    private var hinge: Split? = null
    private var previous: Layout? = null
    private var measuredWindowHeight = 0
    private val primary = ScrollView(host).apply { id = R.id.dictation_scroll; addView(first) }
    private val secondary = ScrollView(host).apply { id = R.id.models_scroll; addView(second) }
    private val panes = object : ViewGroup(host) {
        private var left = 0
        private var top = 0
        private var controlsLeft = 0
        private var controlsTop = 0
        private fun exact(n: Int) = MeasureSpec.makeMeasureSpec(n.coerceAtLeast(1), MeasureSpec.EXACTLY)
        override fun onMeasure(w: Int, h: Int) {
            val fullWidth = MeasureSpec.getSize(w)
            val fullHeight = this@Workspace.measuredWindowHeight
            val width = (fullWidth - inset.left - inset.right).coerceAtLeast(1)
            val height = (fullHeight - inset.top - inset.bottom).coerceAtLeast(1)
            val density = resources.displayMetrics.density
            val bounds = hinge?.let {
                val offset = if (it.layout == Layout.BOOK) inset.left else inset.top
                Split(it.layout, it.start - offset, it.end - offset)
            }
            val split = chooseLayout(width, height, density, bounds)
            val compact = split.layout == Layout.COVER
            val book = split.layout == Layout.BOOK
            val edges = settingsInsets(fullWidth, fullHeight, density, inset, hinge != null)
            val gap = (density * 8).toInt()
            left = edges.left
            val right = fullWidth - edges.right
            val firstWidth = (if (book) inset.left + split.start else right) - left
            heading.measure(exact(firstWidth), 0)
            top = heading.measuredHeight
            val firstHeight = if (split.layout == Layout.TABLETOP) split.start - gap else height
            primary.measure(exact(firstWidth), if (compact) 0 else exact(firstHeight - heading.measuredHeight))
            controlsLeft = if (book) inset.left + split.end else left
            controlsTop = when (split.layout) {
                Layout.BOOK -> top
                Layout.TABLETOP -> split.end + gap
                Layout.COVER -> top + primary.measuredHeight
            }
            secondary.measure(exact(right - controlsLeft),
                if (compact) 0 else exact(height - controlsTop))
            val content = maxOf(height, controlsTop + secondary.measuredHeight)
            setMeasuredDimension(fullWidth, content)
            if (previous != split.layout) {
                this@Workspace.scrollTo(0, 0)
                primary.scrollTo(0, 0)
                secondary.scrollTo(0, 0)
                previous = split.layout
            }
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            heading.layout(left, 0, left + heading.measuredWidth, top)
            primary.layout(left, top, left + primary.measuredWidth, top + primary.measuredHeight)
            secondary.layout(controlsLeft, controlsTop, controlsLeft + secondary.measuredWidth,
                controlsTop + secondary.measuredHeight)
        }
    }
    init {
        // Stable IDs let Android restore the visible part of each pane after a theme change.
        id = R.id.settings_scroll
        panes.addView(primary)
        panes.addView(secondary)
        panes.addView(heading)
        addView(panes, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setOnApplyWindowInsetsListener { _, ins ->
            val safe = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            if (inset != safe) {
                inset = safe
                // Keep scrolled rows out of the status bar and gesture area on the cover.
                setPadding(0, safe.top, 0, safe.bottom)
                panes.requestLayout()
            }
            ins
        }
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measuredWindowHeight = MeasureSpec.getSize(heightMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
    fun observe(scope: CoroutineScope) = scope.launch {
        WindowInfoTracker.getOrCreate(host).windowLayoutInfo(host).collect { info ->
            val fold = info.displayFeatures.filterIsInstance<FoldingFeature>()
                .firstOrNull { it.isSeparating || it.state == FoldingFeature.State.HALF_OPENED }
            hinge = fold?.let {
                val b = it.bounds
                if (it.orientation == FoldingFeature.Orientation.HORIZONTAL)
                    Split(Layout.TABLETOP, b.top, b.bottom) else Split(Layout.BOOK, b.left, b.right)
            }
            panes.requestLayout()
        }
    }
}
