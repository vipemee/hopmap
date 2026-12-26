package io.github.vipemee.hopmap.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.days.ActivityStyle
import io.github.vipemee.hopmap.days.CalendarModel
import io.github.vipemee.hopmap.days.DaySummary
import io.github.vipemee.hopmap.days.DayText
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * U2: the month calendar of the Days screen (month grid, a card for the selected day, a legend). All the rules live in
 * [CalendarModel] (pure, tested); this class only lays the views out. A first tap on a recorded day selects it and shows
 * its card; a tap on the card, or a second tap on the day, opens the day timeline.
 */
internal class CalendarPanel(private val ctx: Context, private val openDay: (String) -> Unit) {

    val view = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val title = TextView(ctx)
    private val prev = MaterialButton(ctx, null, com.google.android.material.R.attr.materialIconButtonStyle)
    private val next = MaterialButton(ctx, null, com.google.android.material.R.attr.materialIconButtonStyle)
    private val weekdays = LinearLayout(ctx)
    private val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val dayCard = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val legendHeader = TextView(ctx)
    private val legendBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val prefs = ctx.getSharedPreferences("hopmap_ui", Context.MODE_PRIVATE)

    private var days: List<DaySummary> = emptyList()
    private var shown: YearMonth = YearMonth.now()
    /** OF-C1: today is selected when the screen opens, as if it had been tapped. */
    private var selected: LocalDate? = LocalDate.now()
    private var range: Pair<YearMonth, YearMonth>? = null
    private val firstDay = WeekFields.of(Locale.getDefault()).firstDayOfWeek
    private val monthFmt = DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault())
    private val dateFmt = DateTimeFormatter.ofPattern("d MMMM", Locale.getDefault())
    private val weekdayFmt = DateTimeFormatter.ofPattern("EEE", Locale.getDefault())

    init {
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun arrow(b: MaterialButton, glyph: String, desc: Int) = b.apply { text = glyph; textSize = 22f; contentDescription = ctx.getString(desc); minWidth = ctx.dp(48); minHeight = ctx.dp(48); insetTop = 0; insetBottom = 0 }
        head.addView(arrow(prev, "<", R.string.cal_prev), LinearLayout.LayoutParams(ctx.dp(56), ctx.dp(48)))
        head.addView(title.apply { textSize = 18f; gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(arrow(next, ">", R.string.cal_next), LinearLayout.LayoutParams(ctx.dp(56), ctx.dp(48)))
        view.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(ctx.dp(8), ctx.dp(8), ctx.dp(8), 0) })
        weekdays.orientation = LinearLayout.HORIZONTAL
        view.addView(weekdays, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(ctx.dp(8), 0, ctx.dp(8), 0) })
        view.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(ctx.dp(8), 0, ctx.dp(8), 0) })
        view.addView(dayCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(ctx.dp(8), ctx.dp(8), ctx.dp(8), 0) })
        legendHeader.apply {
            text = ctx.getString(R.string.cal_legend_show); textSize = 15f; minHeight = ctx.dp(48); gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(16), 0, ctx.dp(16), 0); setTypeface(typeface, android.graphics.Typeface.BOLD)
            isClickable = true; isFocusable = true; setBackgroundResource(ctx.selectableBackground())
            setOnClickListener { setLegendOpen(legendBody.visibility != View.VISIBLE) }
        }
        view.addView(legendHeader)
        view.addView(legendBody)
        buildLegend()
        setLegendOpen(prefs.getBoolean(KEY_LEGEND_OPEN, true))
        prev.setOnClickListener { go(-1) }
        next.setOnClickListener { go(1) }
    }

    private fun setLegendOpen(open: Boolean) {
        legendBody.visibility = if (open) View.VISIBLE else View.GONE
        legendHeader.text = ctx.getString(R.string.cal_legend_show) + "  " + ctx.getString(if (open) R.string.cal_legend_hide_suffix else R.string.cal_legend_show_suffix)
        prefs.edit().putBoolean(KEY_LEGEND_OPEN, open).apply()
    }

    private fun buildLegend() {
        val night = ActivityDots.isNight(ctx)
        val fams = ActivityStyle.families
        for (rowStart in fams.indices step 3) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (f in fams.subList(rowStart, minOf(rowStart + 3, fams.size))) {
                row.addView(TextView(ctx).apply {
                    text = f.title; textSize = 14f; gravity = Gravity.CENTER_VERTICAL; minHeight = ctx.dp(32)
                    val dot = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(f.color(night)); setSize(ctx.dp(14), ctx.dp(14)) }
                    setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null); compoundDrawablePadding = ctx.dp(8)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            legendBody.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(ctx.dp(16), 0, ctx.dp(16), 0) })
        }
        legendBody.addView(TextView(ctx).apply {
            setText(R.string.cal_legend_sizes); textSize = 13f
            setTextColor(ctx.attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(ctx.dp(16), ctx.dp(4), ctx.dp(16), ctx.dp(16)) })
    }

    private fun go(delta: Int) {
        val r = range ?: return
        val m = shown.plusMonths(delta.toLong())
        if (m.isBefore(r.first) || m.isAfter(r.second)) return
        shown = m
        draw()
    }

    /** New data: keeps the month on screen when it is still in range, otherwise opens the newest month. */
    fun setDays(list: List<DaySummary>) {
        days = list
        val today = LocalDate.now()
        range = CalendarModel.monthRange(list, today)
        val r = range
        if (r == null) { grid.removeAllViews(); dayCard.removeAllViews(); title.text = ""; return }
        if (!initialised || shown.isBefore(r.first) || shown.isAfter(r.second)) shown = YearMonth.from(today)
        initialised = true
        draw()
    }
    private var initialised = false

    private fun draw() {
        val today = LocalDate.now()
        val m = CalendarModel.month(shown, days, today, firstDay)
        title.text = shown.format(monthFmt).replaceFirstChar { it.uppercase() }
        val r = range
        prev.isEnabled = r != null && shown.isAfter(r.first)
        next.isEnabled = r != null && shown.isBefore(r.second)
        weekdays.removeAllViews()
        for (d in m.weekdays) weekdays.addView(TextView(ctx).apply {
            text = weekdayFmt.format(d.let { LocalDate.of(2024, 1, 1).plusDays((it.value - 1).toLong()) }); textSize = 12f; gravity = Gravity.CENTER
            setTextColor(ctx.attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        grid.removeAllViews()
        for (week in m.weeks) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in week) {
                val v = CalendarCellView(ctx)
                v.bind(c, c.date == today, c.date == selected, CalendarModel.label(c, today, c.date.format(dateFmt)))
                if (c.state == CalendarModel.State.RECORDED || c.state == CalendarModel.State.EMPTY) v.setOnClickListener { tap(c) }
                row.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            grid.addView(row)
        }
        drawCard()
    }

    private fun tap(c: CalendarModel.Cell) {
        if (selected == c.date) { markUsed(); openDay(c.date.toString()); return }
        selected = c.date
        draw()
    }

    private fun drawCard() {
        dayCard.removeAllViews()
        val sel = selected?.let { s -> days.firstOrNull { it.date == s.toString() } }
        if (sel == null) {
            dayCard.addView(TextView(ctx).apply {
                text = if (selected == LocalDate.now()) DayText.dayTitle(LocalDate.now().toString(), LocalDate.now()) + ": " + ctx.getString(R.string.cal_today_nothing) else ctx.getString(R.string.cal_select_hint); textSize = 14f; setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(8), ctx.dp(8))
                setTextColor(ctx.attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            })
            return
        }
        val today = LocalDate.now()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(ctx.dp(16), ctx.dp(12), ctx.dp(16), ctx.dp(12)); minimumHeight = ctx.dp(72)
            isClickable = true; isFocusable = true; setBackgroundResource(ctx.selectableBackground())
            contentDescription = DayText.dayTitle(sel.date, today) + ". " + DayText.dayDetail(sel) + ". " + ctx.getString(R.string.cal_open_day)
            setOnClickListener { markUsed(); openDay(sel.date) }
        }
        card.addView(TextView(ctx).apply { text = DayText.dayTitle(sel.date, today); textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        card.addView(TextView(ctx).apply { text = DayText.dayDetail(sel); textSize = 15f; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        sel.steps?.takeIf { it > 0 }?.let { n -> card.addView(TextView(ctx).apply { text = DayText.steps(n); textSize = 15f; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }) }
        val night = ActivityDots.isNight(ctx)
        for (d in CalendarModel.dotsOf(sel)) card.addView(TextView(ctx).apply {
            text = CalendarModel.dotText(d); textSize = 15f; gravity = Gravity.CENTER_VERTICAL; minHeight = ctx.dp(32)
            val dot = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(d.family.color(night)); setSize(ctx.dp(14), ctx.dp(14)) }
            setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null); compoundDrawablePadding = ctx.dp(8)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        dayCard.addView(card)
    }

    /** The legend folds itself the first time a day is opened (the owner has understood the dots by then). */
    private fun markUsed() {
        if (!prefs.getBoolean(KEY_LEGEND_SEEN, false)) {
            prefs.edit().putBoolean(KEY_LEGEND_SEEN, true).apply()
            setLegendOpen(false)
        }
    }

    companion object {
        private const val KEY_LEGEND_OPEN = "cal_legend_open"
        private const val KEY_LEGEND_SEEN = "cal_day_opened"
    }
}
