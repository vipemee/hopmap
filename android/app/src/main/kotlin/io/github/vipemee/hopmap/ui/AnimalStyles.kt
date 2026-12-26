package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.R
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * One look per phone: a different animal silhouette AND colour, so two phones are told apart even
 * without relying on colour (colour-blind users, small markers). Port of the viewer's
 * `DEVICE_STYLES` / `frogShapes` (hopmap-viewer, src/main.js): same shapes, same first four
 * colour sets; four more colour sets extend it for bigger groups (index 4..7 reuse the four
 * silhouettes in other colours).
 */
data class AnimalStyle(
    val kind: String,
    val nameRes: Int,
    val fill: Int,
    val stroke: Int,
)

object AnimalStyles {

    val STYLES: List<AnimalStyle> = listOf(
        AnimalStyle("frog", R.string.animal_frog, Color.parseColor("#3CB371"), Color.parseColor("#1D6B42")),
        AnimalStyle("toad", R.string.animal_toad, Color.parseColor("#D99A2B"), Color.parseColor("#8A5A07")),
        AnimalStyle("tadpole", R.string.animal_tadpole, Color.parseColor("#4A90C2"), Color.parseColor("#1F5F8B")),
        AnimalStyle("treefrog", R.string.animal_tree_frog, Color.parseColor("#B565D9"), Color.parseColor("#6D2F8C")),
        AnimalStyle("frog", R.string.animal_red_frog, Color.parseColor("#E06C5A"), Color.parseColor("#9A3426")),
        AnimalStyle("toad", R.string.animal_teal_toad, Color.parseColor("#2FB5A5"), Color.parseColor("#16786D")),
        AnimalStyle("tadpole", R.string.animal_pink_tadpole, Color.parseColor("#E07AA8"), Color.parseColor("#9C3D6C")),
        AnimalStyle("treefrog", R.string.animal_slate_tree_frog, Color.parseColor("#7B8FA3"), Color.parseColor("#3F5266")),
    )

    fun style(index: Int): AnimalStyle = STYLES[Math.floorMod(index, STYLES.size)]

    // The shapes are drawn in the viewer's -18 -14 36 32 box.
    private const val BOX_W = 36f
    private const val BOX_H = 32f

    private val cache = HashMap<String, Bitmap>()

    /** Marker bitmap of one style. [px] = pixels per box unit (density-aware: use ~ density * 1.3). */
    @Synchronized
    fun bitmap(index: Int, px: Float, dimmed: Boolean = false, badge: Boolean = false): Bitmap {
        val key = "${Math.floorMod(index, STYLES.size)}@${px}${if (dimmed) "d" else ""}${if (badge) "w" else ""}"
        cache[key]?.let { return it }
        val bmp = Bitmap.createBitmap((BOX_W * px).toInt(), (BOX_H * px).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(px, px)
        c.translate(18f, 14f) // origin of the viewer's box
        draw(c, style(index), dimmed)
        if (badge) drawWarningBadge(c)
        cache[key] = bmp
        return bmp
    }

    /** ST1-2: a small amber disc with a dark "!" in the top right corner: a shape and a mark, not a colour alone. */
    private fun drawWarningBadge(c: Canvas) {
        circle(c, 11f, -6.5f, 6f, Color.parseColor("#FFB300"), Color.parseColor("#3E2723"))
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3E2723"); textSize = 10f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        c.drawText("!", 11f, -3.2f, t)
    }

    private fun fillPaint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = color }
    private fun strokePaint(color: Int, w: Float) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; this.color = color; strokeWidth = w; strokeCap = Paint.Cap.ROUND }

    private fun ellipse(c: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, fill: Int, stroke: Int) {
        val r = RectF(cx - rx, cy - ry, cx + rx, cy + ry)
        c.drawOval(r, fillPaint(fill))
        c.drawOval(r, strokePaint(stroke, 2f))
    }

    private fun circle(c: Canvas, cx: Float, cy: Float, r: Float, fill: Int, stroke: Int? = null) {
        c.drawCircle(cx, cy, r, fillPaint(fill))
        if (stroke != null) c.drawCircle(cx, cy, r, strokePaint(stroke, 2f))
    }

    private fun eye(c: Canvas, x: Float, y: Float, r: Float, pupil: Float) {
        circle(c, x, y, r, Color.WHITE)
        circle(c, x, y, pupil, Color.parseColor("#111111"))
    }

    private fun draw(c: Canvas, st: AnimalStyle, dimmed: Boolean) {
        val f = if (dimmed) withAlpha(st.fill, 0x80) else st.fill
        val s = if (dimmed) withAlpha(st.stroke, 0x80) else st.stroke
        when (st.kind) {
            "toad" -> {
                ellipse(c, 0f, 5f, 16f, 9f, f, s)
                circle(c, -9f, -2f, 4.5f, f, s); circle(c, 9f, -2f, 4.5f, f, s)
                eye(c, -9f, -3f, 2f, 1f); eye(c, 9f, -3f, 2f, 1f)
                val wart = withAlpha(s, 0x8C)
                circle(c, -5f, 6f, 1.8f, wart); circle(c, 4f, 8f, 1.8f, wart)
                circle(c, -11f, 9f, 1.5f, wart); circle(c, 10f, 5f, 1.5f, wart)
            }
            "tadpole" -> {
                val tail = Path().apply { moveTo(2f, 4f); quadTo(6f, -3f, 9f, 4f); quadTo(12f, 11f, 15f, 4f) }
                c.drawPath(tail, strokePaint(s, 4.5f))
                c.drawPath(tail, strokePaint(f, 2f))
                circle(c, -6f, 3f, 10f, f, s)
                eye(c, -10f, -1f, 2.8f, 1.2f); eye(c, -2f, -1f, 2.8f, 1.2f)
            }
            "treefrog" -> {
                ellipse(c, 0f, 5f, 11f, 8f, f, s)
                circle(c, -6f, -5f, 6f, f, s); circle(c, 6f, -5f, 6f, f, s)
                eye(c, -6f, -5f, 3.2f, 1.7f); eye(c, 6f, -5f, 3.2f, 1.7f)
                val toe = withAlpha(Color.WHITE, 0xD9)
                for ((x, y, r) in listOf(Triple(-13f, 12f, 2.6f), Triple(13f, 12f, 2.6f), Triple(-7f, 14.5f, 2.2f), Triple(7f, 14.5f, 2.2f))) {
                    circle(c, x, y, r, toe, s)
                }
            }
            else -> { // frog
                ellipse(c, 0f, 4f, 14f, 9f, f, s)
                circle(c, -7f, -6f, 5f, f, s); circle(c, 7f, -6f, 5f, f, s)
                eye(c, -7f, -7f, 2f, 1f); eye(c, 7f, -7f, 2f, 1f)
            }
        }
    }

    private fun withAlpha(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
}
