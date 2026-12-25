package pl.mzych.noxoairlog.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import pl.mzych.noxoairlog.R
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Pictures for the widgets. The launcher draws widgets with system fonts and plain views only, so the app's
 * typeface, icons, wavy ring and charts are drawn here. All are white: the widget tints them, so one picture
 * works in light and dark.
 */

private fun bitmap(w: Int, h: Int, draw: Canvas.() -> Unit): Bitmap =
    Bitmap.createBitmap(max(w, 1), max(h, 1), Bitmap.Config.ARGB_8888).also { Canvas(it).draw() }

private fun strokePaint(width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = android.graphics.Color.WHITE
    style = Paint.Style.STROKE
    strokeWidth = width
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
}

/** [text] in the app's Google Sans Flex, wrapped to [maxWidthPx] and cut with "…" after [maxLines]. */
internal fun textArt(context: Context, text: String, sizeSp: Float, weight: Int, maxWidthPx: Int, maxLines: Int): Bitmap {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        typeface = context.resources.getFont(R.font.google_sans_flex)
        fontVariationSettings = "'wght' $weight"
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, context.resources.displayMetrics)
    }
    val width = ceil(Layout.getDesiredWidth(text, paint)).toInt().coerceIn(1, max(maxWidthPx, 1))
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
        .setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build()
    return bitmap(width, layout.height) { layout.draw(this) }
}

/** One of the app's Material icons (they are plain filled paths). */
internal fun iconArt(icon: ImageVector, px: Int): Bitmap = bitmap(px, px) {
    scale(px / icon.viewportWidth, px / icon.viewportHeight)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
    fun draw(group: VectorGroup) {
        for (node in group) when (node) {
            is VectorGroup -> draw(node)
            is VectorPath -> drawPath(PathParser().addPathNodes(node.pathData).toPath().asAndroidPath().apply {
                fillType = if (node.pathFillType == PathFillType.EvenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
            }, paint)
        }
    }
    draw(icon.root)
}

private const val STROKE_DP = 4f
private const val WAVE_DP = 1.6f
private const val WAVELENGTH_DP = 15f

/** The filled part of the app's wavy ring; like there, it is smooth when nearly empty or nearly full. */
internal fun ringArt(progress: Float, px: Int, density: Float): Bitmap = bitmap(px, px) {
    val p = progress.coerceIn(0f, 1f)
    if (p == 0f) return@bitmap
    val r = px / 2f - (STROKE_DP / 2 + WAVE_DP) * density
    val wave = if (p in 0.1f..0.95f) WAVE_DP * density else 0f
    val waves = (2 * PI * r / (WAVELENGTH_DP * density)).roundToInt()
    val steps = max((360 * p).toInt(), 2)
    val path = Path()
    for (i in 0..steps) {
        val a = 2 * PI * p * i / steps
        val rr = r + wave * sin(a * waves)
        val x = (px / 2 + rr * sin(a)).toFloat()
        val y = (px / 2 - rr * cos(a)).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, strokePaint(STROKE_DP * density))
}

/** The empty rest of the ring, with a gap to the filled part. */
internal fun ringTrackArt(progress: Float, px: Int, density: Float): Bitmap = bitmap(px, px) {
    val p = progress.coerceIn(0f, 1f)
    val inset = (STROKE_DP / 2 + WAVE_DP) * density
    val gap = if (p == 0f) 0f else Math.toDegrees(2.0 * STROKE_DP * density / (px / 2 - inset)).toFloat()
    val sweep = 360 * (1 - p) - 2 * gap
    if (sweep > 0) drawArc(inset, inset, px - inset, px - inset, -90 + 360 * p + gap, sweep, false, strokePaint(STROKE_DP * density))
}

/** Line of [values] with a faint area under it and a dot at the newest value; gaps (null) are bridged. */
internal fun sparkArt(values: List<Double?>, minSpan: Double, w: Int, h: Int, density: Float): Bitmap = bitmap(w, h) {
    val points = values.withIndex().filter { it.value != null }
    if (points.size < 2) return@bitmap
    val known = points.map { it.value!! }
    val span = maxOf(known.max() - known.min(), minSpan, 1e-6)
    val low = (known.max() + known.min() - span) / 2
    val dot = 4 * density
    fun x(i: Int) = dot + (w - 2 * dot) * i / values.lastIndex
    fun y(v: Double) = (h - dot - (h - 2 * dot) * (v - low) / span).toFloat()
    val line = Path()
    points.forEachIndexed { n, (i, v) -> if (n == 0) line.moveTo(x(i), y(v!!)) else line.lineTo(x(i), y(v!!)) }
    val area = Path(line).apply {
        lineTo(x(points.last().index), h.toFloat())
        lineTo(x(points.first().index), h.toFloat())
        close()
    }
    drawPath(area, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
    })
    drawPath(line, strokePaint(2.5f * density))
    drawCircle(x(points.last().index), y(known.last()), dot, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE })
}
