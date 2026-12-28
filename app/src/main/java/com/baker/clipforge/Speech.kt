package com.baker.clipforge

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The native bridge to whisper.cpp. */
object Whisper {
    init {
        System.loadLibrary("clipforge_whisper")
    }

    external fun load(path: String): Long
    external fun free(handle: Long)
    external fun progress(): Int
    external fun cancel()
    external fun transcribe(handle: Long, audio: FloatArray, language: String, threads: Int): ByteArray?
}

enum class SpeechModel(val label: String, val file: String) {
    FAST("Fast · 60 MB", "ggml-base-q5_1.bin"),
    BETTER("Better · 190 MB", "ggml-small-q5_1.bin"),
}

enum class SpeechLanguage(val label: String, val code: String) {
    AUTO("Auto detect", "auto"),
    ENGLISH("English", "en"),
    ARABIC("العربية", "ar"),
}

private const val RATE = 16_000
private const val MODELS = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

/** A stretch of sound to caption: which part of a file, and where it lands on the timeline. */
private data class Piece(
    val uri: Uri, val fromMs: Long, val toMs: Long, val at: Long, val speed: Float, val voice: Boolean = false,
)

private fun pieces(p: Project): List<Piece> {
    var offset = 0L
    val fromClips = p.clips.mapNotNull { clip ->
        val at = offset
        offset += clip.outputMs
        if (p.originalMuted || clip.volume == 0f) null
        else Piece(clip.uri, clip.startMs, clip.endMs, at, clip.speed)
    }
    // Spoken versions of on-screen text are already written down.
    val fromVoices = p.voices.filter { it.textId == null }
        .map { Piece(Uri.fromFile(File(it.path)), 0, it.durationMs, it.startMs, 1f, voice = true) }
    return fromClips + fromVoices
}

/** Turns the project's speech into timed words, entirely on the phone. */
class Transcriber(private val context: Context) {
    private fun fileFor(model: SpeechModel) = File(File(context.filesDir, "models").apply { mkdirs() }, model.file)

    fun isReady(model: SpeechModel) = fileFor(model).exists()

    suspend fun words(
        project: Project,
        model: SpeechModel,
        language: SpeechLanguage,
        onStage: (String, Int) -> Unit,
    ): List<Word> = withContext(Dispatchers.IO) {
        val file = fileFor(model)
        if (!file.exists()) download(model, file) { onStage("Downloading speech model", it) }
        val pieces = pieces(project)
        onStage("Listening", 0)
        val handle = Whisper.load(file.absolutePath)
        if (handle == 0L) {
            file.delete()
            error("The speech model was damaged. Try again to download it afresh.")
        }
        try {
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val words = mutableListOf<Word>()
            pieces.forEachIndexed { i, piece ->
                ensureActive()
                var audio = decode(piece.uri, piece.fromMs, piece.toMs) ?: return@forEachIndexed
                val heardMs = audio.size * 1000L / RATE
                // The model gets nothing from less than a second of sound.
                if (audio.size < RATE * 3 / 2) audio = audio.copyOf(RATE * 3 / 2)
                val raw = coroutineScope {
                    val job = async(Dispatchers.Default) { Whisper.transcribe(handle, audio, language.code, threads) }
                    try {
                        while (!job.isCompleted) {
                            onStage("Listening", (i * 100 + Whisper.progress()) / pieces.size)
                            delay(300)
                        }
                    } finally {
                        if (!job.isCompleted) Whisper.cancel()
                    }
                    job.await()
                }
                ensureActive()
                checkNotNull(raw) { "Speech recognition failed" }
                String(raw).lineSequence().forEach { line ->
                    val parts = line.split('\t', limit = 3)
                    if (parts.size < 3) return@forEach
                    val text = parts[2].trim()
                    val start = parts[0].toLong()
                    // Skip sound descriptions such as [Music] or (wind).
                    if (text.isEmpty() || text.first() in "[(*♪" || text.last() in "])♪" || start >= heardMs) {
                        return@forEach
                    }
                    val end = parts[1].toLong().coerceIn(start + 80, maxOf(start + 80, heardMs))
                    words += Word(
                        text,
                        piece.at + (start / piece.speed).toLong(),
                        piece.at + (end / piece.speed).toLong(),
                        piece.voice,
                    )
                }
            }
            words
        } finally {
            Whisper.free(handle)
        }
    }

    private suspend fun download(model: SpeechModel, to: File, onProgress: (Int) -> Unit) {
        val part = File(to.path + ".part")
        val connection = URL(MODELS + model.file).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        try {
            check(connection.responseCode == 200) { "Download failed (${connection.responseCode})" }
            val total = connection.contentLengthLong
            var done = 0L
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (total > 0) onProgress((done * 100 / total).toInt())
                    }
                }
            }
            check(total <= 0 || done == total) { "The download was cut short" }
            check(part.renameTo(to)) { "Could not save the speech model" }
        } catch (e: java.io.IOException) {
            error("Could not download the speech model. Check your internet connection.")
        } finally {
            part.delete()
            connection.disconnect()
        }
    }

    /** The sound between two points as 16 kHz mono, or null if the file has none. */
    private suspend fun decode(uri: Uri, fromMs: Long, toMs: Long): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
            } ?: return null
            var format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            extractor.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            var out = FloatArray(RATE * 30)
            var count = 0
            var phase = 0
            var sum = 0f
            var summed = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (true) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val input = decoder.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(input)!!, 0)
                        if (size < 0 || extractor.sampleTime > toMs * 1000) {
                            decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = decoder.outputFormat
                if (index < 0) {
                    if (inputDone && ++idle > 300) break
                    continue
                }
                idle = 0
                val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val floats = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                val data = decoder.getOutputBuffer(index)!!.apply {
                    position(info.offset)
                    limit(info.offset + info.size)
                }.slice().order(ByteOrder.nativeOrder())
                val frames = info.size / (channels * if (floats) 4 else 2)
                for (frame in 0 until frames) {
                    var mono = 0f
                    repeat(channels) { mono += if (floats) data.float else data.short / 32768f }
                    val timeUs = info.presentationTimeUs + frame * 1_000_000L / rate
                    if (timeUs < fromMs * 1000 || timeUs >= toMs * 1000) continue
                    // Average down (or repeat up) to the model's sample rate.
                    sum += mono / channels
                    summed++
                    phase += RATE
                    while (phase >= rate) {
                        phase -= rate
                        if (count == out.size) out = out.copyOf(out.size * 2)
                        out[count++] = if (summed > 0) sum / summed else out[maxOf(0, count - 2)]
                        sum = 0f
                        summed = 0
                    }
                }
                decoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            return if (count == 0) null else out.copyOf(count)
        } finally {
            codec?.release()
            extractor.release()
        }
    }
}
