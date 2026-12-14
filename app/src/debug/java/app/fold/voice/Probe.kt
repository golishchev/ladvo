package app.fold.voice

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import com.google.mlkit.genai.common.*
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.*
import kotlinx.coroutines.*

/** ADB smoke test. Only the debug APK contains the synthetic Russian speech sample. */
class Probe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        val screen = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val file = targetContext.cacheDir.resolve("test.wav")
        try {
            targetContext.assets.open("test.wav").use { input -> file.outputStream().use { input.copyTo(it) } }
            runBlocking {
                delay(1200)
                for (kind in listOf(Voice.ADVANCED, Voice.BASIC)) {
                    try {
                        val state = inspect(kind, "ru-RU")
                        result.putString(kind.toString(), statusName(state))
                        if (state != FeatureStatus.AVAILABLE) continue
                        val text = withTimeout(30000) {
                            val words = mutableListOf<String>()
                            voiceClient(kind as Voice, "ru-RU").use { client ->
                                AudioSource.fromFile(file).use { src ->
                                    client.startRecognition(speechRecognizerRequest { audioSource = src }).collect {
                                        when (it) {
                                            is SpeechRecognizerResponse.FinalTextResponse -> words.add(it.text)
                                            is SpeechRecognizerResponse.ErrorResponse -> throw it.e
                                            else -> Unit
                                        }
                                    }
                                }
                            }
                            words.joinToString(" ")
                        }
                        result.putString("test_$kind", text.take(110))
                    } catch (e: GenAiException) {
                        result.putString("error_$kind", "${e.errorCode} / ${e.aiCoreErrorCode} " + e.message?.take(120))
                    } catch (e: Exception) { result.putString("error_$kind", e.javaClass.simpleName) }
                }
            }
        } finally {
            file.delete()
            runOnMainSync { screen.finish() }
            finish(0, result)
        }
    }
}
