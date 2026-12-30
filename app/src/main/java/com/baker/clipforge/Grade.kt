@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.util.Log
import android.util.LruCache
import androidx.media3.common.Effect
import androidx.media3.effect.SingleColorLut
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt

/** A colour push picked on a wheel: [x] and [y] are within the unit circle, [light] runs -1..1. */
data class Wheel(val x: Float = 0f, val y: Float = 0f, val light: Float = 0f)

enum class GradePreset(val label: String) {
    NONE("None"), TEAL_ORANGE("Teal & orange"), FILM("Film"), WARM("Warm cinema"),
    BLEACH("Bleach bypass"), NOIR("Cool noir"), GOLDEN("Golden hour"), MOONLIGHT("Moonlight"),
}

/** Points of a straight curve, at inputs 0, 1/4, 1/2, 3/4 and 1. */
val STRAIGHT = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)

data class Grade(
    val preset: GradePreset = GradePreset.NONE,
    /** All channels, then red, green and blue. */
    val curves: List<List<Float>> = List(4) { STRAIGHT },
    val shadows: Wheel = Wheel(),
    val mids: Wheel = Wheel(),
    val highlights: Wheel = Wheel(),
    /** A .cube file kept in the app's storage. */
    val lut: String? = null,
    val lutName: String? = null,
    /** How much of the whole grade shows, 0..1. */
    val strength: Float = 1f,
) {
    val isNeutral: Boolean
        get() = strength <= 0f || (preset == GradePreset.NONE && curves.all { it == STRAIGHT } &&
            shadows == Wheel() && mids == Wheel() && highlights == Wheel() && lut == null)
}

/** The height of a curve at [x], smooth through its five points. */
fun curveAt(points: List<Float>, x: Float): Float {
    val at = x.coerceIn(0f, 1f) * (points.size - 1)
    val i = at.toInt().coerceAtMost(points.size - 2)
    val t = at - i
    val p1 = points[i]
    val p2 = points[i + 1]
    val p0 = if (i > 0) points[i - 1] else 2 * p1 - p2
    val p3 = if (i + 2 < points.size) points[i + 2] else 2 * p2 - p1
    val v = 0.5f * (2 * p1 + (p2 - p0) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t +
        (3 * p1 - p0 - 3 * p2 + p3) * t * t * t)
    return v.coerceIn(0f, 1f)
}

/** A 3D look-up table: [data] holds red, green, blue for each point, red changing fastest. */
class Cube(val size: Int, val data: FloatArray) {
    fun apply(rgb: FloatArray) {
        val max = size - 1
        val r = rgb[0].coerceIn(0f, 1f) * max
        val g = rgb[1].coerceIn(0f, 1f) * max
        val b = rgb[2].coerceIn(0f, 1f) * max
        val r0 = r.toInt().coerceAtMost(max - 1)
        val g0 = g.toInt().coerceAtMost(max - 1)
        val b0 = b.toInt().coerceAtMost(max - 1)
        val fr = r - r0
        val fg = g - g0
        val fb = b - b0
        for (c in 0..2) {
            fun v(dr: Int, dg: Int, db: Int) = data[(((b0 + db) * size + g0 + dg) * size + r0 + dr) * 3 + c]
            fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
            rgb[c] = mix(
                mix(mix(v(0, 0, 0), v(1, 0, 0), fr), mix(v(0, 1, 0), v(1, 1, 0), fr), fg),
                mix(mix(v(0, 0, 1), v(1, 0, 1), fr), mix(v(0, 1, 1), v(1, 1, 1), fr), fg),
                fb,
            )
        }
    }
}

/** Reads the text of a .cube file. Throws with a readable reason if it is not a 3D table. */
fun parseCube(lines: Sequence<String>): Cube {
    var size = 0
    var data = FloatArray(0)
    var count = 0
    for (raw in lines) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("TITLE") || line.startsWith("DOMAIN")) continue
        if (line.startsWith("LUT_1D_SIZE")) error("1D tables are not supported, only 3D")
        if (line.startsWith("LUT_3D_SIZE")) {
            size = line.substringAfter(' ').trim().toInt()
            require(size in 2..65) { "The table size $size is not supported" }
            data = FloatArray(size * size * size * 3)
            continue
        }
        if (!(line[0].isDigit() || line[0] == '-' || line[0] == '.')) continue
        require(size > 0) { "This is not a 3D .cube file" }
        val parts = line.split(' ', '\t').filter { it.isNotEmpty() }
        require(parts.size >= 3 && count + 3 <= data.size) { "The table is damaged" }
        for (i in 0..2) data[count++] = parts[i].toFloat()
    }
    require(size > 0 && count == data.size) { "The table is incomplete" }
    return Cube(size, data)
}

private fun luma(c: FloatArray) = 0.299f * c[0] + 0.587f * c[1] + 0.114f * c[2]

private fun GradePreset.apply(c: FloatArray) {
    val y = luma(c)
    fun contrast(k: Float) = repeat(3) { c[it] = (c[it] - 0.5f) * k + 0.5f }
    fun saturate(k: Float) {
        val now = luma(c)
        repeat(3) { c[it] = now + (c[it] - now) * k }
    }
    /** Pushes dark areas towards one colour and light areas towards another. */
    fun split(dr: Float, dg: Float, db: Float, lr: Float, lg: Float, lb: Float) {
        val dark = (1 - y) * (1 - y)
        val light = y * y
        c[0] += dr * dark + lr * light
        c[1] += dg * dark + lg * light
        c[2] += db * dark + lb * light
    }
    when (this) {
        GradePreset.NONE -> Unit
        GradePreset.TEAL_ORANGE -> { split(-0.10f, 0.03f, 0.12f, 0.12f, 0.03f, -0.10f); contrast(1.08f); saturate(1.1f) }
        GradePreset.FILM -> { repeat(3) { c[it] = 0.06f + c[it] * 0.88f }; split(0f, 0.01f, 0.03f, 0.04f, 0.02f, -0.02f); saturate(0.85f) }
        GradePreset.WARM -> { split(0.02f, 0f, -0.01f, 0.08f, 0.03f, -0.06f); contrast(1.1f); saturate(1.05f) }
        GradePreset.BLEACH -> { saturate(0.45f); contrast(1.35f) }
        GradePreset.NOIR -> { saturate(0.15f); split(-0.02f, 0f, 0.07f, 0f, 0.01f, 0.03f); contrast(1.3f) }
        GradePreset.GOLDEN -> { split(0.05f, 0.02f, -0.04f, 0.14f, 0.07f, -0.10f); saturate(1.1f) }
        GradePreset.MOONLIGHT -> { saturate(0.6f); repeat(3) { c[it] *= 0.85f }; split(-0.04f, 0f, 0.10f, -0.06f, 0.02f, 0.12f) }
    }
    repeat(3) { c[it] = c[it].coerceIn(0f, 1f) }
}

/** The colour a wheel leans to, as an amount for each of red, green and blue. */
private fun tint(w: Wheel, channel: Int): Float {
    val angle = kotlin.math.atan2(w.y, w.x)
    val radius = kotlin.math.hypot(w.x, w.y).coerceAtMost(1f)
    return radius * cos(angle - channel * 2 * PI.toFloat() / 3)
}

/** One colour through the whole grade. */
fun Grade.map(rgb: FloatArray, cube: Cube?) {
    val before = rgb.copyOf()
    preset.apply(rgb)
    for (i in 0..2) {
        var v = curveAt(curves[i + 1], curveAt(curves[0], rgb[i]))
        // Lift moves the shadows, gain the highlights and gamma what lies between.
        v += (tint(shadows, i) * 0.2f + shadows.light * 0.25f) * (1 - v)
        v *= 1 + tint(highlights, i) * 0.35f + highlights.light * 0.5f
        val gamma = 1 + tint(mids, i) * 0.5f + mids.light * 0.6f
        rgb[i] = v.coerceIn(0f, 1f).pow(1 / gamma.coerceAtLeast(0.2f))
    }
    cube?.apply(rgb)
    for (i in 0..2) rgb[i] = (before[i] + (rgb[i] - before[i]) * strength).coerceIn(0f, 1f)
}

private const val TABLE = 32
private val built = LruCache<Grade, SingleColorLut>(8)
private val cubes = LruCache<String, Cube>(2)

private fun cubeAt(path: String): Cube? = cubes.get(path)
    ?: runCatching { File(path).useLines { parseCube(it) } }
        .onFailure { Log.w("ClipForge", "Could not read the LUT", it) }.getOrNull()
        ?.also { cubes.put(path, it) }

/** The grade as one GPU look-up table, shared by preview and export. Null when it changes nothing. */
fun Grade.effect(): Effect? {
    if (isNeutral) return null
    built.get(this)?.let { return it }
    val cube = lut?.let(::cubeAt)
    val rgb = FloatArray(3)
    val table = Array(TABLE) { r ->
        Array(TABLE) { g ->
            IntArray(TABLE) { b ->
                rgb[0] = r / (TABLE - 1f)
                rgb[1] = g / (TABLE - 1f)
                rgb[2] = b / (TABLE - 1f)
                map(rgb, cube)
                android.graphics.Color.rgb(
                    (rgb[0] * 255).roundToInt(), (rgb[1] * 255).roundToInt(), (rgb[2] * 255).roundToInt()
                )
            }
        }
    }
    return SingleColorLut.createFromCube(table).also { built.put(this, it) }
}
