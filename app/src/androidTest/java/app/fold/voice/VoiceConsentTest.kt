package app.fold.voice

import android.content.Context
import android.os.Bundle
import java.util.UUID

internal fun testVoiceConsent(context: Context, results: Bundle) {
    val name = "voice-test-" + UUID.randomUUID()
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    try {
        // A previous model choice alone must not activate the experimental SDK.
        prefs.edit().putString("lang", "en-US").putString("voiceEn", "ADVANCED").apply()
        check(SpeechOptions.read(prefs).voice == Voice.GIGA)
        check(!SpeechOptions.read(prefs).googleSpeechBeta)
        prefs.edit().putBoolean("googleSpeechBeta", true).apply()
        check(SpeechOptions.read(prefs).voice == Voice.ADVANCED)
        prefs.edit().putString("lang", MIXED).apply()
        check(SpeechOptions.read(prefs).voice == Voice.GIGA)
        check(SpeechOptions.read(prefs).googleSpeechBeta)
        prefs.edit().putString("lang", "ru-RU").putString("voiceRu", "BASIC")
            .putBoolean("googleSpeechBeta", false).apply()
        check(SpeechOptions.read(prefs).voice == Voice.GIGA)
        check(!SpeechOptions.read(prefs).googleSpeechBeta)
        results.putString("voice_opt_in", "OK")
    } finally {
        context.deleteSharedPreferences(name)
    }
}
