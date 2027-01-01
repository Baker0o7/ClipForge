package com.baker.clipforge

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import android.graphics.Color
import android.util.Log
import android.media.MediaMetadataRetriever
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

enum class EditStyle(val label: String, val about: String) {
    TALKING("Talking", "Cuts pauses and stumbles, zooms in on your face, adds captions"),
    HIGHLIGHTS("Highlights", "Picks sharp, lively moments, favouring faces and smiles, cut to your music"),
    CINEMATIC("Cinematic", "Keeps your story, with soft crossfades and a film look"),
}

data class AutoOptions(
    val style: EditStyle,
    val captions: Boolean,
    val vertical: Boolean,
    /** How long a highlights video should be. */
    val lengthMs: Long = 30_000,
    /** Cut filler words and repeated words out of talking. */
    val tidy: Boolean = false,
)

/** Where a face is in a frame, as fractions of its width and height, and how broadly it smiles. */
class Face(val x: Float, val y: Float, val size: Float, val smile: Float, val frameAspect: Float)

/** How good the picture is at moments through a clip, [stepMs] apart. */
class Scores(val stepMs: Long, val values: FloatArray)

/**
 * Looks at frames of [clip] and marks each for detail (in focus), movement and being well lit.
 * Not for the main thread.
 */
fun scoreClip(context: Context, clip: Clip, onFrame: () -> Unit): Scores {
    val finder = faceFinder()
    val length = clip.endMs - clip.startMs
    val step = maxOf(500L, length / 60)
    val count = (length / step).toInt().coerceAtLeast(1)
    val values = FloatArray(count)
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, clip.uri)
        var last: IntArray? = null
        for (i in 0 until count) {
            onFrame()
            val at = clip.startMs + i * step + step / 2
            val large = retriever.getScaledFrameAtTime(
                at.coerceAtMost(clip.endMs - 50) * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 360, 360
            ) ?: continue
            val face = find(finder, large)
            val shrink = 96f / maxOf(large.width, large.height)
            val frame = Bitmap.createScaledBitmap(
                large, (large.width * shrink).toInt().coerceAtLeast(2), (large.height * shrink).toInt().coerceAtLeast(2), true
            )
            val w = frame.width
            val h = frame.height
            val pixels = IntArray(w * h).also { frame.getPixels(it, 0, w, 0, 0, w, h) }
            val luma = IntArray(w * h) {
                val c = pixels[it]
                (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            }
            var detail = 0L
            var lost = 0
            for (y in 0 until h - 1) for (x in 0 until w - 1) {
                val p = y * w + x
                detail += abs(luma[p] - luma[p + 1]) + abs(luma[p] - luma[p + w])
                if (luma[p] < 16 || luma[p] > 240) lost++
            }
            val before = last
            var motion = 0L
            if (before != null && before.size == luma.size) for (p in luma.indices) motion += abs(luma[p] - before[p])
            last = luma
            val area = (w * h).toFloat()
            // Some movement is good; a wild swing of the camera is not better still.
            // People make a moment worth keeping, and smiling ones more so.
            val people = if (face == null) 0f else 0.5f + minOf(face.size * 3, 0.3f) + 0.6f * face.smile
            values[i] = minOf(detail / area / 20f, 1.5f) + minOf(motion / area / 20f, 1f) - 1.5f * lost / area + people
        }
    } catch (e: Exception) {
        // With nothing to judge by, every moment counts the same.
    } finally {
        retriever.release()
        finder.close()
    }
    return Scores(step, values)
}

private fun faceFinder() = FaceDetection.getClient(
    FaceDetectorOptions.Builder()
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
        .setMinFaceSize(0.1f)
        .build()
)

/** The biggest face in [frame], or null if there is none or it cannot be looked for. */
private fun find(finder: FaceDetector, frame: Bitmap): Face? = runCatching {
    // The detector needs full colour and an even width.
    val width = frame.width / 2 * 2
    val usable = Bitmap.createBitmap(frame, 0, 0, width, frame.height).let {
        if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false)
    }
    Tasks.await(finder.process(InputImage.fromBitmap(usable, 0)))
        .maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
        ?.let {
            val box = it.boundingBox
            Face(
                box.exactCenterX() / width, box.exactCenterY() / frame.height,
                box.width().toFloat() * box.height() / (width * frame.height),
                it.smilingProbability?.coerceIn(0f, 1f) ?: 0f, width.toFloat() / frame.height,
            )
        }
}.onFailure { Log.w("ClipForge", "Face detection failed", it) }.getOrNull()

/** Up to [count] stretches of [shotMs] that do not overlap, the best first, as offsets into the clip. */
fun bestShots(scores: Scores, clipMs: Long, shotMs: Long, count: Int): List<LongRange> {
    if (clipMs <= shotMs) return listOf(0L..clipMs)
    val starts = 0..((clipMs - shotMs) / 250).toInt()
    fun worth(start: Long): Float {
        var sum = 0f
        var n = 0
        var t = start
        while (t < start + shotMs) {
            sum += scores.values[(t / scores.stepMs).toInt().coerceIn(0, scores.values.size - 1)]
            n++
            t += 250
        }
        // The very start and end of a recording are usually someone reaching for the button.
        val edge = if (start < 500 || start + shotMs > clipMs - 500) 0.15f else 0f
        return sum / n - edge
    }
    val ranked = starts.map { it * 250L }.sortedByDescending(::worth)
    val taken = mutableListOf<LongRange>()
    for (start in ranked) {
        if (taken.size == count) break
        if (taken.none { start < it.last && it.first < start + shotMs }) taken += start..(start + shotMs)
    }
    return taken
}

/** Shots from across [clips], in the order they were filmed, adding up to about [lengthMs]. */
fun highlights(clips: List<Clip>, scores: List<Scores>, lengthMs: Long, shotMs: Long, newId: () -> Long): List<Clip> {
    val total = clips.sumOf { it.outputMs }.coerceAtLeast(1)
    val wanted = ceil(lengthMs.toDouble() / shotMs).toInt().coerceAtLeast(1)
    return clips.flatMapIndexed { i, clip ->
        // Longer clips give more shots, and every clip gives at least one.
        val share = (wanted * clip.outputMs.toDouble() / total).roundToInt().coerceAtLeast(1)
        val length = clip.endMs - clip.startMs
        val source = (shotMs * clip.speed).toLong()
        bestShots(scores[i], length, source, share).sortedBy { it.first }.mapIndexed { n, range ->
            clip.copy(
                id = if (n == 0) clip.id else newId(),
                startMs = clip.startMs + range.first,
                endMs = (clip.startMs + range.last).coerceAtMost(clip.endMs),
                transition = Transition.NONE,
            )
        }
    }
}

/** A transition on every other cut, taking turns, so that it does not grow tiresome. */
fun withTransitions(clips: List<Clip>): List<Clip> {
    val kinds = listOf(Transition.CROSSFADE, Transition.SMOOTH_ZOOM, Transition.SWIPE, Transition.BLUR)
    return clips.mapIndexed { i, c -> c.copy(transition = if (i > 0 && i % 2 == 0) kinds[(i / 2 - 1) % kinds.size] else Transition.NONE) }
}

private const val PUNCH = 1.18f

/**
 * Moves closer on every other piece, which hides a jump cut, aiming at the face if one is found.
 * [outAspect] is the width of the video divided by its height. Not for the main thread.
 */
fun withPunchIns(context: Context, clips: List<Clip>, outAspect: Float): List<Clip> {
    val finder = faceFinder()
    val retriever = MediaMetadataRetriever()
    try {
        return clips.mapIndexed { i, clip ->
            if (i % 2 != 1 || clip.zoom > 1f) return@mapIndexed clip
            val face = if (clip.turns != 0) null else runCatching {
                retriever.setDataSource(context, clip.uri)
                retriever.getScaledFrameAtTime(
                    (clip.startMs + clip.endMs) / 2 * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 480, 480
                )?.let { find(finder, it) }
            }.getOrNull()
            // With no face, a little above the middle is where one usually is.
            if (face == null) return@mapIndexed clip.copy(zoom = PUNCH, panX = 0f, panY = -0.15f)
            // Where the face lands in the video, from -1 to 1, after the picture is fitted or filled.
            val wider = face.frameAspect > outAspect
            val across = if (wider == clip.fill) face.frameAspect / outAspect else 1f
            val down = if (wider == clip.fill) 1f else outAspect / face.frameAspect
            val x = (face.x * 2 - 1) * across * if (clip.mirrored) -1 else 1
            val y = (face.y * 2 - 1) * down
            val reach = PUNCH / (PUNCH - 1)
            clip.copy(zoom = PUNCH, panX = (x * reach).coerceIn(-1f, 1f), panY = (y * reach).coerceIn(-1f, 1f))
        }
    } finally {
        retriever.release()
        finder.close()
    }
}
