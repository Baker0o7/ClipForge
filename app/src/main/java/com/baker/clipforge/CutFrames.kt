package com.baker.clipforge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.util.Log

/**
 * The last frame of [clip] as it appears in a [width] by [height] video, with the clip's own
 * rotation, mirroring, fit and zoom. Colour effects are not included.
 */
fun outgoingFrame(context: Context, clip: Clip, width: Int, height: Int): Bitmap? {
    val retriever = MediaMetadataRetriever()
    val frame = try {
        retriever.setDataSource(context, clip.uri)
        val side = maxOf(width, height)
        // A little before the end, as the very end of a video often has no frame.
        retriever.getScaledFrameAtTime(
            (clip.endMs - 60).coerceAtLeast(clip.startMs) * 1000, MediaMetadataRetriever.OPTION_CLOSEST, side, side
        )
    } catch (e: Exception) {
        Log.w("ClipForge", "No frame for the transition", e)
        null
    } finally {
        retriever.release()
    } ?: return null

    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    Canvas(out).apply {
        drawColor(Color.BLACK)
        val turned = clip.turns % 2 != 0
        val w = (if (turned) frame.height else frame.width).toFloat()
        val h = (if (turned) frame.width else frame.height).toFloat()
        val fit = if (clip.fill) maxOf(width / w, height / h) else minOf(width / w, height / h)
        val zoom = clip.zoom.coerceAtLeast(1f)
        translate(
            width / 2f - clip.panX * (zoom - 1) * width / 2,
            height / 2f - clip.panY * (zoom - 1) * height / 2,
        )
        scale(fit * zoom, fit * zoom)
        rotate(clip.turns * 90f)
        if (clip.mirrored) scale(-1f, 1f)
        drawBitmap(frame, -frame.width / 2f, -frame.height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
    }
    return out
}
