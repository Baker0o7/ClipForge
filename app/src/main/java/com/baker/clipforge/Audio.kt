package com.baker.clipforge

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

const val SAMPLE_RATE = 16_000

/** The sound between two points as 16 kHz mono, or null if the file has none. */
suspend fun decodeMono(context: Context, uri: Uri, fromMs: Long, toMs: Long): FloatArray? {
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

        var out = FloatArray(SAMPLE_RATE * 30)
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
                phase += SAMPLE_RATE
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
