@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How long a new freeze frame shows, and how far Trim can stretch it. */
const val FREEZE_MS = 2000L
const val FREEZE_MAX_MS = 5000L

private const val MAX_SIDE = 1920

/**
 * Turns one frame of a video into a short still video, so that a freeze frame is an ordinary clip
 * that previews, trims and exports like any other.
 */
class Freezer(private val context: Context) {
    val folder: File get() = File(context.filesDir, "frozen").apply { mkdirs() }

    /** Call from the main thread. [atMs] is a position in the source video. */
    suspend fun run(uri: Uri, atMs: Long): File {
        val stamp = System.currentTimeMillis()
        val picture = File(folder, "frame_$stamp.png")
        val output = File(folder, "freeze_$stamp.mp4")
        var finished = false
        var transformer: Transformer? = null
        try {
            withContext(Dispatchers.IO) { grab(uri, atMs, picture) }
            val done = CompletableDeferred<Unit>()
            val item = EditedMediaItem.Builder(
                MediaItem.Builder()
                    .setUri(Uri.fromFile(picture))
                    .setImageDurationMs(FREEZE_MAX_MS)
                    .build()
            ).setFrameRate(30).build()
            transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        done.complete(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException,
                    ) {
                        done.completeExceptionally(exportException)
                    }
                })
                .build()
            val composition =
                Composition.Builder(listOf(EditedMediaItemSequence.Builder(item).build())).build()
            transformer.start(composition, output.absolutePath)
            done.await()
            finished = true
            return output
        } finally {
            picture.delete()
            if (!finished) {
                transformer?.cancel()
                output.delete()
            }
        }
    }

    /** Saves the frame the right way up, with even sides that an encoder will accept. */
    private fun grab(uri: Uri, atMs: Long, to: File) {
        val retriever = MediaMetadataRetriever()
        val frame = try {
            retriever.setDataSource(context, uri)
            retriever.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
        } finally {
            retriever.release()
        } ?: error("That frame could not be read")
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(frame.width, frame.height))
        val width = ((frame.width * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val height = ((frame.height * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val sized = Bitmap.createScaledBitmap(frame, width, height, true)
        to.outputStream().use { sized.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
