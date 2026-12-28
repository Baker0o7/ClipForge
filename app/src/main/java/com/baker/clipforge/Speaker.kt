package com.baker.clipforge

import android.content.Context
import android.media.MediaMetadataRetriever
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout

/** Reads text into a sound file with the phone's own text-to-speech voice. */
class Speaker(private val context: Context) {
    /** Returns the file and its length. Call from the main thread. */
    suspend fun speak(text: String, folder: File): Pair<File, Long> {
        val ready = CompletableDeferred<Boolean>()
        val engine = TextToSpeech(context) { ready.complete(it == TextToSpeech.SUCCESS) }
        val file = File(folder, "speech_${System.currentTimeMillis()}.wav")
        var finished = false
        try {
            return withTimeout(30_000) {
                check(ready.await()) { "This phone has no text-to-speech voice" }
                val done = CompletableDeferred<Boolean>()
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        done.complete(true)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        done.complete(false)
                    }
                })
                val queued = engine.synthesizeToFile(text, null, file, "speech")
                check(queued == TextToSpeech.SUCCESS && done.await()) { "The text could not be read" }
                val r = MediaMetadataRetriever()
                val length = try {
                    r.setDataSource(file.absolutePath)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
                } finally {
                    r.release()
                }
                check(length > 0) { "The voice produced no sound" }
                finished = true
                file to length
            }
        } finally {
            engine.shutdown()
            if (!finished) file.delete()
        }
    }
}
