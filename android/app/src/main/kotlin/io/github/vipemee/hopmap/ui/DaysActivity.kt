package io.github.vipemee.hopmap.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.DayText
import io.github.vipemee.hopmap.days.DaySummary
import io.github.vipemee.hopmap.days.DaysRepository
import io.github.vipemee.hopmap.util.LogFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * D3-2, screen 1 of docs/DAYS-UX.md: one card per day that has data, newest first, one detail line each.
 * Tap = the day timeline. Computed on the phone from the filtered trace, no network, no permission.
 */
class DaysActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var stepsRow: TextView
    private val stepsLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        StepsPermission.onResult(this, ok); updateStepsRow()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.days_title)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply {
            setPadding(dp(16), dp(16), dp(16), dp(8)); textSize = 15f; visibility = View.GONE
            setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        // D2-3: one muted line where the steps would be; a tap explains, then asks. Gone for good after the first answer.
        stepsRow = TextView(this).apply {
            setPadding(dp(16), dp(12), dp(16), dp(12)); textSize = 15f; minimumHeight = dp(48); gravity = Gravity.CENTER_VERTICAL
            setText(R.string.steps_row); visibility = View.GONE; isClickable = true; isFocusable = true
            setBackgroundResource(selectableBackground())
            setOnClickListener { StepsPermission.explainThenAsk(this@DaysActivity, stepsLauncher) { updateStepsRow() } }
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(stepsRow)
        root.addView(status)
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun updateStepsRow() {
        uiScope.launch {
            val show = withContext(Dispatchers.IO) { !SecureStore.loadStepsPromptDone(this@DaysActivity) } && StepsPermission.missing(this@DaysActivity)
            stepsRow.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    override fun onResume() {
        super.onResume()
        updateStepsRow()
        load()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    private fun load() {
        val t0 = System.currentTimeMillis()
        uiScope.launch {
            val store = withContext(Dispatchers.IO) { SecureStore.daysStore(this@DaysActivity) }
            val retention = withContext(Dispatchers.IO) { SecureStore.loadUserRetentionDays(this@DaysActivity) }
            val synthetic = io.github.vipemee.hopmap.trace.TraceBench.useBench
            supportActionBar?.subtitle = (if (synthetic) "SYNTHETIC TEST DATA - " else "") + DayText.period(retention)
            // 1. What is already stored: shown at once.
            val stored = withContext(Dispatchers.IO) { DaysRepository.loadSummaries(store, DaysRepository.mergeTolMs(this@DaysActivity)) }
            val t1 = System.currentTimeMillis()
            render(stored, working = true)
            val tPaint = System.currentTimeMillis()
            // 2. Bring today and yesterday (and any day not summarised yet) up to date, then show the result.
            val written = withContext(Dispatchers.IO) { DaysRepository.refresh(this@DaysActivity, store) }
            val fresh = if (written > 0) withContext(Dispatchers.IO) { DaysRepository.loadSummaries(store, DaysRepository.mergeTolMs(this@DaysActivity)) } else stored
            render(fresh, working = false)
            val t2 = System.currentTimeMillis()
            // Counts and milliseconds only, never content (F4 habit).
            LogFile.log("Days", "list: stored=${stored.size} shown=${fresh.size} rebuilt=$written first paint ${tPaint - t0} ms (read ${t1 - t0}) complete ${t2 - t0} ms")
        }
    }

    private fun render(days: List<DaySummary>, working: Boolean) {
        list.removeAllViews()
        if (days.isEmpty()) {
            status.visibility = View.VISIBLE
            status.text = getString(if (working) R.string.days_working else R.string.days_empty)
            return
        }
        status.visibility = View.GONE
        val today = LocalDate.now()
        for (d in days) {
            list.addView(dayCard(this, DayText.dayTitle(d.date, today), DayText.dayDetail(d), d.steps?.takeIf { it > 0 }?.let { DayText.steps(it) }) {
                startActivity(Intent(this, DayActivity::class.java).putExtra(DayActivity.EXTRA_DATE, d.date))
            })
        }
    }

    companion object {
        /** A row of the Days list or of a timeline: at least 56 dp high, large target, one or two lines. */
        fun dayCard(ctx: Context, title: String, line2: String?, line3: String?, onClick: () -> Unit): View {
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(16), ctx.dp(12), ctx.dp(16), ctx.dp(12))
                minimumHeight = ctx.dp(72)
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true; isFocusable = true
                setBackgroundResource(ctx.selectableBackground())
                setOnClickListener { onClick() }
            }
            box.addView(TextView(ctx).apply { text = title; textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD) })
            if (line2 != null) box.addView(TextView(ctx).apply { text = line2; textSize = 15f })
            if (line3 != null) box.addView(TextView(ctx).apply {
                text = line3; textSize = 15f
                setTextColor(ctx.attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            })
            val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            wrap.addView(box)
            wrap.addView(View(ctx).apply { setBackgroundColor(ctx.attrColor(com.google.android.material.R.attr.colorOutline)); alpha = 0.3f }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            return wrap
        }
    }
}

internal fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

internal fun Context.attrColor(attr: Int): Int {
    val tv = TypedValue()
    theme.resolveAttribute(attr, tv, true)
    return tv.data
}

internal fun Context.selectableBackground(): Int {
    val tv = TypedValue()
    theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
    return tv.resourceId
}
