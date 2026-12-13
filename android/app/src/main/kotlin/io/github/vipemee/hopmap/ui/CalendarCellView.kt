package io.github.vipemee.hopmap.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import io.github.vipemee.hopmap.days.CalendarModel

/**
 * U2: one day of the month grid. Draws the date number and the activity dots, each family in its FIXED slot (a 3 x 2 block:
 * walk, run, bike on the first row, car, public transport, other on the second), the size by the duration bucket, the colour
 * from ActivityStyle. No text other than the date. A recorded day without trip shows a faint hollow ring; a day without
 * summary shows nothing; a day outside the recorded period is grey. The whole cell has one spoken label.
 */
internal class CalendarCellView(ctx: Context) : View(ctx) {

    private var cell: CalendarModel.Cell? = null
    private var isToday = false
    private var isSelected = false
    private val night = ActivityDots.isNight(ctx)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 13f * ctx.resources.displayMetrics.scaledDensity }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(2).toFloat() }
    private val rect = RectF()
    private val onSurface = ctx.attrColor(com.google.android.material.R.attr.colorOnSurface)
    private val muted = ctx.attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
    private val primary = ctx.attrColor(androidx.appcompat.R.attr.colorPrimary)
    private val outline = ctx.attrColor(com.google.android.material.R.attr.colorOutline)

    fun bind(c: CalendarModel.Cell, today: Boolean, selected: Boolean, description: String) {
        cell = c; isToday = today; isSelected = selected
        contentDescription = description
        val tappable = c.state == CalendarModel.State.RECORDED || c.state == CalendarModel.State.EMPTY
        isClickable = tappable; isFocusable = tappable
        // Cells that are not days of the month still exist for the layout but stay out of the way of a screen reader.
        importantForAccessibility = if (c.inMonth) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), context.dp(64))
    }

    override fun onDraw(canvas: Canvas) {
        val c = cell ?: return
        val w = width.toFloat()
        val d = context.resources.displayMetrics.density
        val pad = 2 * d
        rect.set(pad, pad, w - pad, height - pad)
        if (isSelected) { fill.style = Paint.Style.FILL; fill.color = primary; fill.alpha = 40; canvas.drawRoundRect(rect, 8 * d, 8 * d, fill) }
        if (isToday) { line.color = primary; line.alpha = 255; canvas.drawRoundRect(rect, 8 * d, 8 * d, line) }
        val grey = c.state == CalendarModel.State.OUTSIDE || !c.inMonth
        text.color = if (grey) muted else onSurface
        text.alpha = if (grey) 110 else 255
        canvas.drawText(c.date.dayOfMonth.toString(), w / 2, 18 * d, text)
        // The dot block: 3 columns x 2 rows under the number.
        val colW = (w - 2 * pad) / 3f
        val top = 26 * d
        val rowH = 17 * d
        when (c.state) {
            CalendarModel.State.RECORDED -> for (dot in c.dots) {
                val col = dot.slot % 3
                val row = dot.slot / 3
                val cx = pad + colW * col + colW / 2
                val cy = top + rowH * row + rowH / 2
                fill.style = Paint.Style.FILL
                fill.color = dot.family.color(night)
                fill.alpha = if (c.inMonth) 255 else 120
                canvas.drawCircle(cx, cy, CalendarModel.sizeDp(dot.bucket) * d / 2f, fill)
            }
            CalendarModel.State.EMPTY -> {
                line.color = outline; line.alpha = 130; line.strokeWidth = 1.5f * d
                canvas.drawCircle(w / 2, top + rowH, 6 * d, line)
                line.strokeWidth = 2 * d
            }
            else -> {}
        }
    }
}
