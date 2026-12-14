package app.fold.voice

import android.content.Context
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import java.util.UUID

/** Run on the UI thread. The fake control never attaches or vibrates the device. */
internal fun testCaptureFeedback(context: Context, results: Bundle) {
    val signals = mutableListOf<Int>()
    val control = object : View(context) {
        var visible = true
        override fun isShown() = visible
        override fun performHapticFeedback(feedbackConstant: Int): Boolean {
            signals.add(feedbackConstant)
            return true
        }
    }
    val onPulse = HapticFeedbackConstants.TOGGLE_ON
    val offPulse = HapticFeedbackConstants.TOGGLE_OFF
    val name = "capture-feedback-test-${UUID.randomUUID()}"
    try {
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val defaults = CaptureOptions.read(prefs)
        check(defaults == CaptureOptions(false, true))
        CaptureFeedback(control, defaults).apply {
            stop() // Microphone failed to open.
            check(!control.keepScreenOn && signals.isEmpty())
        }
        CaptureFeedback(control, defaults).apply {
            start()
            start()
            check(!control.keepScreenOn && signals == listOf(onPulse))
            stop()
            stop()
            check(signals == listOf(onPulse, offPulse))
        }
        signals.clear()
        prefs.edit().putBoolean("keepScreenOn", true).putBoolean("vibrate", false).apply()
        val silent = CaptureOptions.read(prefs)
        check(silent == CaptureOptions(true, false))
        val old = CaptureFeedback(control, silent)
        old.start()
        check(control.keepScreenOn && signals.isEmpty())
        old.cancel()
        check(!control.keepScreenOn && signals.isEmpty())
        val enabled = CaptureOptions(true, true)
        CaptureFeedback(control, enabled).apply {
            start()
            old.stop() // Delayed cleanup cannot release another capture's flag.
            check(control.keepScreenOn && signals == listOf(onPulse))
            stop()
            check(!control.keepScreenOn && signals == listOf(onPulse, offPulse))
        }
        signals.clear()
        CaptureFeedback(control, enabled).apply {
            start()
            control.visible = false
            stop()
            check(!control.keepScreenOn && signals == listOf(onPulse))
        }
        signals.clear()
        CaptureFeedback(control, enabled).apply {
            start()
            check(!control.keepScreenOn && signals.isEmpty())
        }
        control.visible = true
        CaptureFeedback(control, enabled).apply {
            cancel()
            start()
            stop()
            check(!control.keepScreenOn && signals.isEmpty())
        }
        results.putString("capture_feedback", "OK")
    } finally {
        context.deleteSharedPreferences(name)
    }
}
