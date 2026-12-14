package app.fold.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/** Mono, 16 kHz. A fake stream in tests never opens the device microphone. */
internal interface PcmStream : AutoCloseable {
    fun read(frame: FloatArray): Boolean
}

internal class Microphone : PcmStream {
    private val samples = ShortArray(512)
    private var reads = 0
    @SuppressLint("MissingPermission") // The floating button checks RECORD_AUDIO before capture.
    private val recorder = AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setBufferSizeInBytes(32_000)
        .build()

    init {
        try {
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Нет доступа к микрофону" }
        } catch (e: Exception) {
            recorder.release()
            throw e
        }
    }

    override fun read(frame: FloatArray): Boolean {
        var offset = 0
        while (offset < samples.size) {
            val n = recorder.read(samples, offset, samples.size - offset, AudioRecord.READ_BLOCKING)
            check(n > 0) { "Прерван доступ к микрофону" }
            offset += n
        }
        if (reads++ % 16 == 0) {
            check(recorder.activeRecordingConfiguration?.isClientSilenced != true) { "Android отключил микрофон" }
        }
        for (i in samples.indices) frame[i] = samples[i] / 32768f
        return true
    }

    override fun close() { recorder.release() }
}
