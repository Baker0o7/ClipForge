package com.baker.clipforge

import android.graphics.Typeface
import android.net.Uri

const val MIN_CLIP_MS = 300L
const val FADE_MS = 250L

/** Voice changer presets. [pitch] multiplies the pitch without changing the speed. */
enum class VoiceFx(val label: String, val pitch: Float) {
    NONE("Normal", 1f),
    CHIPMUNK("Chipmunk", 1.6f),
    HIGH("High", 1.25f),
    DEEP("Deep", 0.8f),
    GIANT("Giant", 0.65f),
}

/** A recorded take, placed at [startMs] on the output timeline. */
data class Voice(val id: Long, val path: String, val startMs: Long, val durationMs: Long, val textId: Long? = null) {
    val endMs: Long get() = startMs + durationMs
}

data class Clip(
    val id: Long,
    val uri: Uri,
    val sourceMs: Long,
    val startMs: Long = 0,
    val endMs: Long = sourceMs,
    val speed: Float = 1f,
    val volume: Float = 1f,
    /** Clockwise quarter turns, 0..3. */
    val turns: Int = 0,
    val mirrored: Boolean = false,
    /** Crop to cover the whole frame instead of letterboxing. */
    val fill: Boolean = false,
    val fx: VideoFx = VideoFx.NONE,
    /** How the video cuts from the previous clip into this one. */
    val transition: Transition = Transition.NONE,
    val voiceFx: VoiceFx = VoiceFx.NONE,
    /** Magnification, 1 or more. The pans run -1..1 and pick which part stays in view. */
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
    /** The video as it was before green screen was applied, so it can be redone or removed. */
    val original: Original? = null,
) {
    /** Length on the output timeline, after speed. */
    val outputMs: Long get() = ((endMs - startMs) / speed).toLong()
}

/** The stretch of video a green screen copy was made from. */
data class Original(val uri: Uri, val sourceMs: Long, val startMs: Long, val endMs: Long)

/** [shortSide] sizes the picture unless [width] and [height] are set. 0 for [fps] or [mbps] means automatic. */
data class ExportSettings(
    val shortSide: Int = 720,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val hevc: Boolean = false,
    val mbps: Int = 0,
) {
    val custom: Boolean get() = width >= 144 && height >= 144
}

/** x/y are the centre of the text as a fraction of the frame; size is a fraction of frame width. */
data class TextItem(
    val id: Long,
    val text: String,
    val color: Int,
    val size: Float,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val startMs: Long = 0,
    val endMs: Long = Long.MAX_VALUE,
    val boxed: Boolean = false,
    val anim: TextAnim = TextAnim.NONE,
    val font: TextFont = TextFont.CLASSIC,
)

/** A picture laid over the video. Position and size work as they do for [TextItem]. */
data class Sticker(
    val id: Long,
    val uri: Uri,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val size: Float = 0.35f,
    val startMs: Long = 0,
    val endMs: Long = Long.MAX_VALUE,
)

/** A second video playing over the main one. [aspect] is height divided by width. */
data class Pip(
    val id: Long,
    val uri: Uri,
    val durationMs: Long,
    val aspect: Float,
    val hasSound: Boolean,
    val startMs: Long,
    val x: Float = 0.7f,
    val y: Float = 0.25f,
    val size: Float = 0.4f,
    val volume: Float = 1f,
) {
    val endMs: Long get() = startMs + durationMs
}

data class Project(
    val clips: List<Clip> = emptyList(),
    val texts: List<TextItem> = emptyList(),
    val filter: Filter = Filter.NONE,
    val music: Uri? = null,
    val originalMuted: Boolean = false,
    val musicVolume: Float = 0.8f,
    val voices: List<Voice> = emptyList(),
    val fades: Boolean = false,
    val export: ExportSettings = ExportSettings(),
    val stickers: List<Sticker> = emptyList(),
    val musicStartMs: Long = 0,
    /** Brightness and contrast run -1..1, saturation -100..100. Zero leaves the picture alone. */
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    /** Sharpening plus a small lift to contrast and colour. */
    val enhance: Boolean = false,
    val pips: List<Pip> = emptyList(),
    val ratio: Ratio = Ratio.TALL,
    val captions: List<Caption> = emptyList(),
    val captionColor: Int = 0xFFFFD60A.toInt(),
    /** Height of the caption's centre and its lettering size, as fractions of the frame. */
    val captionY: Float = 0.76f,
    val captionSize: Float = 0.07f,
    val grade: Grade = Grade(),
    /** Beat times in the music file, and that file's length. */
    val beats: List<Long> = emptyList(),
    val songMs: Long = 0,
) {
    /** The shape the preview lays out, with a short side of 720. */
    val frameWidth: Int
        get() = if (!export.custom) ratio.width else even(export.width * 720f / minOf(export.width, export.height))
    val frameHeight: Int
        get() = if (!export.custom) ratio.height else even(export.height * 720f / minOf(export.width, export.height))
    val outWidth: Int
        get() = even(if (export.custom) export.width.toFloat() else ratio.width * export.shortSide / 720f)
    val outHeight: Int
        get() = even(if (export.custom) export.height.toFloat() else ratio.height * export.shortSide / 720f)
    private fun even(v: Float) = (v / 2).toInt() * 2
    val durationMs: Long get() = clips.sumOf { it.outputMs }
    fun offsetOf(index: Int): Long = clips.take(index).sumOf { it.outputMs }

    /** Picture brightness at [ms]: dips to 0 at the start, the end and every cut when fades are on. */
    fun brightnessAt(ms: Long): Float {
        if (!fades) return 1f
        var boundary = 0L
        var nearest = kotlin.math.abs(ms)
        for (clip in clips) {
            boundary += clip.outputMs
            nearest = minOf(nearest, kotlin.math.abs(ms - boundary))
        }
        return (nearest.toFloat() / FADE_MS).coerceIn(0f, 1f)
    }
}

/** Background colour for boxed text: whatever contrasts with the letters. */
fun boxColor(textColor: Int): Int {
    val light = ((textColor shr 16 and 255) * 299 + (textColor shr 8 and 255) * 587 +
        (textColor and 255) * 114) / 1000 > 140
    return if (light) 0xCC000000.toInt() else 0xCCFFFFFF.toInt()
}

const val ANIM_MS = 350L

enum class TextAnim(val label: String) { NONE("None"), FADE("Fade"), POP("Pop"), RISE("Rise") }

/** How a text looks at one instant. [rise] is how far below its place it is, as a fraction of the frame. */
data class Pose(val alpha: Float = 1f, val scale: Float = 1f, val rise: Float = 0f)

/** Shared by preview and export so both move the same way. */
fun TextItem.poseAt(ms: Long): Pose {
    if (anim == TextAnim.NONE) return Pose()
    val t = ((ms - startMs).toFloat() / ANIM_MS).coerceIn(0f, 1f)
    val eased = 1 - (1 - t) * (1 - t)
    return when (anim) {
        TextAnim.NONE -> Pose()
        // Fade also fades out again, when the text has an end time.
        TextAnim.FADE -> Pose(
            alpha = if (endMs == Long.MAX_VALUE) t else minOf(t, ((endMs - ms).toFloat() / ANIM_MS).coerceIn(0f, 1f))
        )
        TextAnim.POP -> Pose(alpha = t, scale = 0.4f + 0.6f * eased)
        TextAnim.RISE -> Pose(alpha = t, rise = 0.08f * (1 - eased))
    }
}

/** Fonts that ship with Android. Some phone makers swap in their own look for a few of these. */
enum class TextFont(val label: String, private val family: String, private val style: Int = Typeface.NORMAL) {
    CLASSIC("Classic", "sans-serif"),
    BOLD("Bold", "sans-serif", Typeface.BOLD),
    HEAVY("Heavy", "sans-serif-black"),
    THIN("Thin", "sans-serif-thin"),
    CONDENSED("Tall", "sans-serif-condensed", Typeface.BOLD),
    SERIF("Serif", "serif"),
    ELEGANT("Elegant", "serif", Typeface.ITALIC),
    TYPEWRITER("Typewriter", "serif-monospace"),
    MONO("Mono", "monospace"),
    HANDWRITING("Script", "cursive", Typeface.BOLD),
    CASUAL("Casual", "casual"),
    CAPS("Caps", "sans-serif-smallcaps");

    val typeface: Typeface by lazy { Typeface.create(family, style) }
}

/** Shape of the output video, with its size at 720p. Text and stickers scale with the shorter side. */
enum class Ratio(val label: String, val width: Int, val height: Int) {
    TALL("9:16", 720, 1280),
    PORTRAIT("4:5", 720, 900),
    SQUARE("1:1", 720, 720),
    WIDE("16:9", 1280, 720),
}
