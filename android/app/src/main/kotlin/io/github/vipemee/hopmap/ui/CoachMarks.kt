package io.github.vipemee.hopmap.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import io.github.vipemee.hopmap.R

/**
 * OF-D1, second half of the guided tour: the Map is darkened except for ONE real button at a time, with a card that says what it does.
 * A [Mark] marked `live` lets the tap through to the real button, so the user can really press it; "Next" always goes on.
 */
@SuppressLint("ViewConstructor")
class CoachMarks private constructor(private val activity: Activity, private val marks: List<Mark>) : FrameLayout(activity) {

    /** [target] null = nothing to point at (the text alone). [live] = the real button works under the hole. */
    class Mark(val target: View?, val text: Int, val live: Boolean = false)

    private var i = 0
    private val hole = RectF()
    private val shade = Paint().apply { color = 0xB3000000.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; style = Paint.Style.STROKE; strokeWidth = activity.dp(3).toFloat() }
    private val label = TextView(activity).apply { textSize = 16f }
    private val nextButton = MaterialButton(activity).apply { setOnClickListener { show(i + 1) } }
    private val card = MaterialCardView(activity).apply { radius = activity.dp(12).toFloat() }
    private val relayout = ViewTreeObserverListener()

    private inner class ViewTreeObserverListener : android.view.ViewTreeObserver.OnGlobalLayoutListener {
        override fun onGlobalLayout() { place() }
    }

    init {
        setWillNotDraw(false)
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; val p = activity.dp(16); setPadding(p, p, p, activity.dp(8)) }
        box.addView(label)
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        row.addView(MaterialButton(activity, null, com.google.android.material.R.attr.borderlessButtonStyle).apply { setText(R.string.tour_skip); setOnClickListener { close() } })
        row.addView(nextButton)
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(box)
        addView(card, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply { val m = activity.dp(20); setMargins(m, m, m, m) })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalLayoutListener(relayout)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(relayout)
        super.onDetachedFromWindow()
    }

    private fun show(k: Int) {
        if (k >= marks.size) { close(); return }
        i = k
        label.setText(marks[k].text)
        nextButton.setText(if (k == marks.size - 1) R.string.tour_done else R.string.tour_next)
        place()
        card.announceForAccessibility(label.text)
    }

    private fun place() {
        val t = marks.getOrNull(i)?.target?.takeIf { it.isShown && it.width > 0 }
        if (t == null) hole.setEmpty() else {
            val a = IntArray(2); val b = IntArray(2)
            t.getLocationOnScreen(a); getLocationOnScreen(b)
            val pad = activity.dp(8).toFloat()
            hole.set(a[0] - b[0] - pad, a[1] - b[1] - pad, a[0] - b[0] + t.width + pad, a[1] - b[1] + t.height + pad)
        }
        // The card stays away from the hole: in the other half of the screen.
        val g = when { hole.isEmpty -> Gravity.CENTER; hole.centerY() > height / 2f -> Gravity.TOP; else -> Gravity.BOTTOM }
        val lp = card.layoutParams as LayoutParams
        if (lp.gravity != g) { lp.gravity = g; card.layoutParams = lp }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = activity.dp(16).toFloat()
        val p = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            if (!hole.isEmpty) addRoundRect(hole, r, r, Path.Direction.CW)
        }
        canvas.drawPath(p, shade)
        if (!hole.isEmpty) canvas.drawRoundRect(hole, r, r, ring)
    }

    /** Everything under the dark part is out of reach; the real button of a live mark is not. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean = !(marks[i].live && hole.contains(e.x, e.y))

    private fun close() { (parent as? ViewGroup)?.removeView(this) }

    companion object {
        fun start(activity: Activity, marks: List<Mark>) {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            for (k in root.childCount - 1 downTo 0) if (root.getChildAt(k) is CoachMarks) root.removeViewAt(k)
            val v = CoachMarks(activity, marks)
            root.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            v.elevation = activity.dp(16).toFloat() // above the round buttons, which have a shadow of their own
            v.show(0)
        }
    }
}
