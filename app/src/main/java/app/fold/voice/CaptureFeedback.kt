package app.fold.voice

import android.content.SharedPreferences
import android.view.HapticFeedbackConstants
import android.view.View

internal data class CaptureOptions(val keepScreenOn: Boolean, val vibrate: Boolean) {
    companion object {
        const val KEEP_SCREEN_ON = "keepScreenOn"
        const val VIBRATE = "vibrate"

        fun read(prefs: SharedPreferences) = CaptureOptions(
            keepScreenOn = prefs.getBoolean(KEEP_SCREEN_ON, false),
            vibrate = prefs.getBoolean(VIBRATE, true)
        )
    }
}

/** One instance per capture. Only the visible recording control owns the screen flag. */
internal class CaptureFeedback(private val view: View, private val options: CaptureOptions) {
    private enum class State { WAITING, RECORDING, FINISHED }
    private var state = State.WAITING

    fun start() {
        if (state != State.WAITING || !view.isShown) return
        state = State.RECORDING
        if (options.keepScreenOn) view.keepScreenOn = true
        if (options.vibrate) view.performHapticFeedback(HapticFeedbackConstants.TOGGLE_ON)
    }

    fun stop() = finish(signal = true)
    fun cancel() = finish(signal = false)

    private fun finish(signal: Boolean) {
        val wasRecording = state == State.RECORDING
        state = State.FINISHED
        if (!wasRecording) return
        if (options.keepScreenOn) view.keepScreenOn = false
        if (signal && options.vibrate && view.isShown) {
            view.performHapticFeedback(HapticFeedbackConstants.TOGGLE_OFF)
        }
    }
}
