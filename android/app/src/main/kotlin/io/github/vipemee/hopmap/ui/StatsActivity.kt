package io.github.vipemee.hopmap.ui

import android.os.Bundle
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.DaySummary
import io.github.vipemee.hopmap.days.DayText
import io.github.vipemee.hopmap.days.DaysRepository
import io.github.vipemee.hopmap.days.ModeStats
import io.github.vipemee.hopmap.days.PeriodStats
import io.github.vipemee.hopmap.days.StatsCalc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * D7-1, screen 4 of docs/DAYS-UX.md: Week / Month / All, one row per activity (time and distance), a steps line, and
 * one tap deeper the trips, mean, typical, fast and slow speed. Read-only: every number comes from the day summaries
 * on this phone (no trace read, no network, nothing uploaded). Never the single maximum speed.
 */
class StatsActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var periodLine: TextView
    private lateinit var limitsLine: TextView
    private lateinit var list: LinearLayout
    private var summaries: List<DaySummary> = emptyList()
    private var choice = R.id.stats_btn_all
    private val open = HashSet<String>() // activities whose detail is open

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.stats_title)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val group = MaterialButtonToggleGroup(this).apply { isSingleSelection = true; isSelectionRequired = true }
        fun btn(id: Int, label: Int) = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.id = id; setText(label); minHeight = dp(48)
        }
        group.addView(btn(R.id.stats_btn_week, R.string.stats_week), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        group.addView(btn(R.id.stats_btn_month, R.string.stats_month), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        group.addView(btn(R.id.stats_btn_all, R.string.stats_all), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        group.check(choice)
        group.addOnButtonCheckedListener { _, id, checked -> if (checked) { choice = id; render() } }
        root.addView(group, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(16), dp(12), dp(16), dp(4)) })
        periodLine = TextView(this).apply { textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(dp(16), dp(12), dp(16), dp(2)) }
        limitsLine = TextView(this).apply {
            textSize = 14f; setPadding(dp(16), 0, dp(16), dp(8)); visibility = View.GONE
            setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(periodLine)
        root.addView(limitsLine)
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        uiScope.launch {
            val store = withContext(Dispatchers.IO) { SecureStore.daysStore(this@StatsActivity) }
            summaries = withContext(Dispatchers.IO) { DaysRepository.loadSummaries(store, DaysRepository.mergeTolMs(this@StatsActivity)) }
            render()
            // Bring today and yesterday up to date like the Days screen does, then show the result.
            val written = withContext(Dispatchers.IO) { DaysRepository.refresh(this@StatsActivity, store) }
            if (written > 0) {
                summaries = withContext(Dispatchers.IO) { DaysRepository.loadSummaries(store, DaysRepository.mergeTolMs(this@StatsActivity)) }
                render()
            }
        }
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    private fun render() {
        val requested = when (choice) { R.id.stats_btn_week -> 7; R.id.stats_btn_month -> 30; else -> null }
        val s = StatsCalc.period(summaries, LocalDate.now(), requested, SecureStore.loadStatsFastPercentile(this), SecureStore.loadStatsSlowPercentile(this))
        list.removeAllViews()
        if (s.isEmpty) {
            periodLine.text = ""
            limitsLine.visibility = View.GONE
            list.addView(note(getString(R.string.stats_empty)))
            return
        }
        periodLine.text = DayText.statsPeriod(s.spanDays).replaceFirstChar { it.uppercase() }
        val limits = DayText.statsLimits(s)
        limitsLine.visibility = if (limits == null) View.GONE else View.VISIBLE
        limitsLine.text = limits ?: ""
        val total = s.modes.sumOf { it.seconds }.coerceAtLeast(1)
        for (m in s.modes) list.addView(modeRow(m, s, total))
        if (s.stepsMeanPerDay != null && s.stepsBestDay != null) {
            list.addView(plainRow(getString(R.string.stats_row_steps), DayText.statsSteps(s.stepsMeanPerDay, s.stepsBestDay)))
        }
        // OF-C4: the trace of the period on the map ("All" is the whole trace that the Journal's Trace card used to open).
        list.addView(MaterialButton(this).apply {
            setText(R.string.stats_show_trace); minHeight = dp(48)
            setOnClickListener { showTrace(requested) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(16), dp(16), dp(16), dp(16)) })
    }

    private fun showTrace(days: Int?) {
        val i = android.content.Intent(this, MapActivity::class.java).putExtra(MapActivity.EXTRA_FROM_STATS, true)
        if (days == null) i.putExtra(MapActivity.EXTRA_SHOW_TRACE, true) else {
            val zone = java.time.ZoneId.systemDefault()
            val today = LocalDate.now()
            i.putExtra(MapActivity.EXTRA_FROM_MS, today.minusDays(days - 1L).atStartOfDay(zone).toInstant().toEpochMilli())
                .putExtra(MapActivity.EXTRA_TO_MS, today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1)
        }
        startActivity(i)
    }

    private fun note(text: String) = TextView(this).apply {
        this.text = text; textSize = 15f; setPadding(dp(16), dp(16), dp(16), dp(16))
        setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun plainRow(left: String, right: String): View {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56); setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        line.addView(TextView(this).apply { text = left; textSize = 17f; setTypeface(typeface, android.graphics.Typeface.BOLD) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        line.addView(TextView(this).apply { text = right; textSize = 15f; gravity = Gravity.END },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return line
    }

    /** One activity: label and totals on one line, a thin bar of its share of the time, the detail only after a tap. */
    private fun modeRow(m: ModeStats, s: PeriodStats, totalS: Long): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(56); setPadding(dp(16), dp(8), dp(16), dp(8))
            isClickable = true; isFocusable = true
            setBackgroundResource(selectableBackground())
        }
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        line.addView(TextView(this).apply { text = DayText.statsLabel(m); textSize = 17f; setTypeface(typeface, if (DayText.statsBold(m)) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL) /* UI-A2 */; ActivityDots.mark(this, m.mode) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        line.addView(TextView(this).apply { text = DayText.statsTotals(m); textSize = 15f; gravity = Gravity.END },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(line)
        // One plain bar: the share of the moving time (a comparison at a glance, no axis, no number).
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val share = (m.seconds.toFloat() / totalS).coerceIn(0.02f, 1f)
        bar.addView(View(this).apply { setBackgroundColor(ActivityDots.color(this@StatsActivity, m.mode)) }, LinearLayout.LayoutParams(0, dp(4), share))
        bar.addView(View(this), LinearLayout.LayoutParams(0, dp(4), 1f - share))
        box.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        val detail = TextView(this).apply {
            text = DayText.statsDetail(m); textSize = 15f; setPadding(0, dp(8), 0, 0)
            visibility = if (m.mode in open) View.VISIBLE else View.GONE
            setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        box.addView(detail)
        box.setOnClickListener {
            if (m.mode in open) { open.remove(m.mode); detail.visibility = View.GONE } else { open.add(m.mode); detail.visibility = View.VISIBLE }
        }
        return box
    }
}
