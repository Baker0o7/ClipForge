package com.baker.clipforge

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.File

/** Records one voiceover take at a time into app storage. */
class Recorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L

    val folder: File get() = File(context.filesDir, "voice").apply { mkdirs() }

    /** Returns false if the microphone could not be opened. */
    fun start(): Boolean {
        val target = File(folder, "voice_${System.currentTimeMillis()}.m4a")
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44_100)
            r.setAudioEncodingBitRate(128_000)
            r.setOutputFile(target.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            file = target
            startedAt = SystemClock.elapsedRealtime()
            true
        } catch (e: Exception) {
            r.release()
            target.delete()
            false
        }
    }

    /** Returns the take and its length, or null if it was too short to keep. */
    fun stop(): Pair<File, Long>? {
        val r = recorder ?: return null
        val target = file ?: return null
        val length = SystemClock.elapsedRealtime() - startedAt
        recorder = null
        file = null
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        if (!ok || length < MIN_CLIP_MS) {
            target.delete()
            return null
        }
        return target to length
    }
}
