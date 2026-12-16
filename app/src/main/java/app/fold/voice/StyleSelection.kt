package app.fold.voice

import android.content.SharedPreferences
import android.view.View
import androidx.core.content.edit
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach

/** One saved selection for both pickers. A queued phrase retains its own immutable copy. */
internal data class StyleSelection(val style: Style, val custom: String) {
    companion object {
        const val STYLE = "style"
        const val CUSTOM = "custom"

        fun read(prefs: SharedPreferences): StyleSelection {
            val custom = prefs.getString(CUSTOM, null).orEmpty()
            val name = prefs.getString(STYLE, null)
            val style = Style.entries.find { it.name == name && (it != Style.CUSTOM || custom.isNotBlank()) }
            return StyleSelection(style ?: Style.CLEAN, custom)
        }

        fun select(prefs: SharedPreferences, style: Style, custom: String? = null): Boolean {
            // A menu can outlive an edit that cleared the custom instruction.
            if (style == Style.CUSTOM && (custom ?: prefs.getString(CUSTOM, null)).isNullOrBlank()) return false
            prefs.edit {
                putString(STYLE, style.name)
                if (custom != null) putString(CUSTOM, custom)
            }
            return true
        }
    }
}

/** Ladvo can stay visible in a second window while the user types in another app. */
internal fun View.observeStyle(prefs: SharedPreferences, changed: () -> Unit) {
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == StyleSelection.STYLE || key == StyleSelection.CUSTOM || key == null) changed()
    }
    // A selection can change between building the list and its first frame.
    prefs.registerOnSharedPreferenceChangeListener(listener)
    doOnAttach { doOnDetach { prefs.unregisterOnSharedPreferenceChangeListener(listener) } }
}
