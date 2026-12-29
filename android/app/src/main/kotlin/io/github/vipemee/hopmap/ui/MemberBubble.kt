package io.github.vipemee.hopmap.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PointF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.MvSettings
import org.maplibre.android.annotations.Marker
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.max
import kotlin.math.min

/**
 * FW: the bubble of a group member. MapLibre's own popup goes away with its marker, and the markers are drawn again at every
 * reading, so this one is a view of the app laid over the map: it stays until the user closes it (a tap elsewhere, or the cross).
 * After the tap it waits for news of the member's phone ([RefreshWait]), then the icon hops to where it is. It only looks at what
 * the map already reads: no request and no reading of its own. Main thread only.
 */
class MemberBubble(
    private val context: Context,
    private val host: FrameLayout,
    private val map: () -> MapLibreMap?,
    private val moveCamera: (org.maplibre.android.camera.CameraUpdate, Double, () -> Unit) -> Unit,
    private val timeText: (Long) -> String,
) {
    /** A member as last drawn. */
    class Member(val key: String, val marker: Marker, val at: RefreshWait.Snapshot, val describe: () -> Text)

    /** What the bubble says of a member now. [kind]: what it already tells of their phone, null = only the age of the position. */
    data class Text(val title: String, val snippet: String, val kind: MemberPresence.Kind?)

    var openKey: String? = null
        private set
    private var wait: RefreshWait? = null
    private var member: Member? = null
    private var hop: ValueAnimator? = null

    private val d = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private var card: View? = null
    private lateinit var title: TextView
    private lateinit var snippet: TextView
    private lateinit var status: TextView
    private lateinit var frogs: FrogWaitView

    private val tick = object : Runnable {
        override fun run() {
            val w = wait ?: return
            w.expire(System.currentTimeMillis())
            show() // SB: the ages stay true while the bubble is open
            host.postDelayed(this, 1000L)
        }
    }

    /** Returns the wait as it begins, for the diagnostic log. */
    fun open(m: Member, synced: Boolean, canAsk: Boolean, freshMs: Long, timeoutMs: Long): String {
        close()
        openKey = m.key
        member = m
        val now = System.currentTimeMillis()
        val w = RefreshWait(now, m.at, synced, canAsk, freshMs, timeoutMs).also { wait = it }
        build()
        show()
        host.post(tick)
        return w.describe(now)
    }

    fun close() {
        host.removeCallbacks(tick)
        hop?.cancel(); hop = null
        card?.let { frogs.stop(); host.removeView(it) }
        card = null
        openKey = null
        member = null
        wait = null
    }

    /** The screen is not visible: nothing moves. */
    fun pause() {
        host.removeCallbacks(tick)
        hop?.cancel(); hop = null
        if (card != null) frogs.stop()
    }

    fun resume() {
        if (card == null) return
        show()
        host.post(tick)
    }

    /** The markers were drawn again. A member no longer on the map (hidden, stopped sharing) takes the bubble with it. */
    fun onDrawn(members: List<Member>, synced: Boolean) {
        val w = wait ?: return
        val m = members.firstOrNull { it.key == openKey } ?: return close()
        val from = member?.marker?.position
        member = m
        hop?.cancel(); hop = null
        if (w.update(m.at, synced, System.currentTimeMillis()) && from != null) goTo(m, from) else place()
        show()
    }

    /** Moves the map only when the new place cannot be seen, keeping the old one in sight; then the icon hops. */
    private fun goTo(m: Member, from: LatLng) {
        val to = m.marker.position
        val mv = map() ?: return
        val width = host.width.toFloat()
        val height = host.height.toFloat()
        if (width <= 0f || height <= 0f) return place()
        val freeTop = dp(96).toFloat()
        val freeBottom = height - dp(96)
        val at = mv.projection.toScreenLocation(to)
        setIcon(m, from)
        if (io.github.vipemee.hopmap.trace.TraceHop.padSeen(at.x, at.y, width, freeTop, freeBottom, dp(32).toFloat(), dp(32).toFloat())) return hop(m, from, to)
        var zoom = mv.cameraPosition.zoom
        var target = to
        if (from.latitude != to.latitude || from.longitude != to.longitude) {
            val bounds = LatLngBounds.Builder().include(from).include(to).build()
            // Room above for the bubble, never more than the map has.
            val top = min(freeTop + (card?.height ?: 0), height * 0.5f).toInt()
            mv.getCameraForLatLngBounds(bounds, intArrayOf(dp(48), top, dp(48), dp(120)))?.let { c ->
                val t = c.target
                if (t != null && c.zoom < zoom) { zoom = c.zoom; target = t }
            }
        }
        moveCamera(CameraUpdateFactory.newLatLngZoom(target, zoom), zoom) { if (member === m) hop(m, from, to) }
    }

    private fun setIcon(m: Member, at: LatLng) {
        m.marker.position = at
        map()?.updateMarker(m.marker)
        place()
    }

    /** An arc on the screen from [from] to [to]; the same place gives a jump on the spot. */
    private fun hop(m: Member, from: LatLng, to: LatLng) {
        hop?.cancel()
        hop = null
        val ms = MvSettings.get(context, MvSettings.TRACE_HOP_MS).toLong()
        if (ms <= 0L || animationsRemoved(context)) return setIcon(m, to)
        hop = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { a ->
                val mv = map() ?: return@addUpdateListener
                val t = a.animatedValue as Float
                val p = mv.projection.toScreenLocation(from)
                val q = mv.projection.toScreenLocation(to)
                val y = p.y + (q.y - p.y) * t - 4f * t * (1f - t) * dp(48)
                setIcon(m, mv.projection.fromScreenLocation(PointF(p.x + (q.x - p.x) * t, y)))
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = setIcon(m, to)
            })
            start()
        }
    }

    private fun build() {
        title = TextView(context).apply { textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        snippet = TextView(context).apply { textSize = 13f }
        frogs = FrogWaitView(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        status = TextView(context).apply { textSize = 13f; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val text = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), 0, dp(10))
            addView(title); addView(snippet); addView(frogs); addView(status)
        }
        // Large fonts and landscape: the text scrolls inside the bubble.
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = (host.height * 0.55f).toInt().coerceAtLeast(dp(120))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply { addView(text) }
        val cross = ImageButton(context).apply {
            setImageResource(R.drawable.ic_close)
            background = null
            contentDescription = context.getString(R.string.bubble_close)
            setOnClickListener { this@MemberBubble.close() }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(cross, LinearLayout.LayoutParams(dp(48), dp(48)).apply { gravity = Gravity.TOP })
        }
        val c = MaterialCardView(context).apply {
            radius = dp(12).toFloat()
            cardElevation = dp(10).toFloat()
            isClickable = true // a tap on the bubble does not reach the map
            addView(row)
        }
        host.addView(c, FrameLayout.LayoutParams(min(dp(300), max(host.width - dp(32), dp(200))), ViewGroup.LayoutParams.WRAP_CONTENT))
        c.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        card = c
    }

    private fun show() {
        if (card == null) return
        val m = member ?: return
        val w = wait ?: return
        val text = m.describe()
        if (title.text.toString() != text.title) title.text = text.title
        if (snippet.text.toString() != text.snippet) snippet.text = text.snippet
        val waiting = w.state == RefreshWait.State.WAITING
        frogs.visibility = if (waiting) View.VISIBLE else View.GONE
        if (waiting) frogs.start() else frogs.stop()
        val line = when (BubbleLine.of(w, text.kind, System.currentTimeMillis())) {
            BubbleLine.NONE -> ""
            BubbleLine.WAITING -> context.getString(R.string.bubble_waiting)
            BubbleLine.JUST_SENT -> context.getString(R.string.bubble_fresh)
            BubbleLine.NO_NEWER_PLACE -> context.getString(R.string.bubble_no_newer_place)
            BubbleLine.NEWS_AT -> context.getString(R.string.bubble_arrived, timeText(w.answeredMs))
            BubbleLine.ANSWERED -> context.getString(R.string.bubble_answered)
            BubbleLine.REFUSED -> context.getString(R.string.bubble_refused)
            BubbleLine.BUSY -> context.getString(R.string.bubble_busy)
            BubbleLine.NOT_ASKED -> context.getString(R.string.bubble_not_asked)
            BubbleLine.NO_ANSWER -> context.getString(R.string.bubble_no_answer)
            BubbleLine.NO_ANSWER_YET -> context.getString(R.string.bubble_no_answer_present)
        }
        if (status.text.toString() != line) status.text = line // said once by TalkBack
        status.visibility = if (line.isEmpty()) View.GONE else View.VISIBLE
        place()
    }

    /** Above the icon, else below it, always inside the map. Called at every camera move. */
    fun place() {
        val c = card ?: return
        val m = member ?: return
        val mv = map() ?: return
        val at = mv.projection.toScreenLocation(m.marker.position)
        val gap = dp(28)
        val x = (at.x - c.width / 2f).coerceIn(0f, max(0f, (host.width - c.width).toFloat()))
        var y = at.y - gap - c.height
        if (y < dp(8)) y = at.y + gap
        c.x = x
        c.y = y.coerceIn(0f, max(0f, (host.height - c.height).toFloat()))
    }
}
