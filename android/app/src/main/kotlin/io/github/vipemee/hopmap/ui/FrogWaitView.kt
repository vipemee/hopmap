package io.github.vipemee.hopmap.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.provider.Settings
import android.view.View
import android.view.animation.LinearInterpolator
import io.github.vipemee.hopmap.trace.TracePond
import io.github.vipemee.pond.ui.AnimalStyles

/** The system setting "Remove animations" (it sets the animation scale to 0). */
fun animationsRemoved(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/**
 * FW: the frog of the app ([AnimalStyles]) hopping back and forth between two lily pads (the colours of the pads of My trace)
 * while a fresh position is awaited. Still when the system says to remove animations; it runs only while it can be seen.
 */
class FrogWaitView(context: Context) : View(context) {

    private val d = resources.displayMetrics.density
    private val frog = AnimalStyles.bitmap(0, d * 0.9f)
    private val padFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(TracePond.PAD_FILL[0]) }
    private val padStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(TracePond.PAD_STROKE[0]); style = Paint.Style.STROKE; strokeWidth = 1.5f * d
    }
    private val pad = RectF()
    private var phase = 0f
    private var animator: ValueAnimator? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(resolveSize((160 * d).toInt(), widthMeasureSpec), (60 * d).toInt())

    fun start() {
        if (animator != null || animationsRemoved(context)) return
        animator = ValueAnimator.ofFloat(0f, 2f).apply {
            duration = 2400L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && visibility == VISIBLE) start() else stop()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val padW = 46 * d
        val padH = 16 * d
        val y = height - padH / 2 - 2 * d
        val left = padW / 2 + 2 * d
        val right = width - left
        for (x in floatArrayOf(left, right)) {
            pad.set(x - padW / 2, y - padH / 2, x + padW / 2, y + padH / 2)
            // A lily pad: a flat disc with a notch.
            canvas.drawArc(pad, -60f, 330f, true, padFill)
            canvas.drawArc(pad, -60f, 330f, true, padStroke)
        }
        // One jump takes the first 70% of each way, then the frog rests on the pad.
        val forward = phase < 1f
        val t = ((phase % 1f) / 0.7f).coerceAtMost(1f)
        val from = if (forward) left else right
        val to = if (forward) right else left
        val x = from + (to - from) * t
        val lift = 4f * t * (1f - t) * 24 * d
        canvas.drawBitmap(frog, x - frog.width / 2f, y - frog.height * 0.85f - lift, null)
    }
}
