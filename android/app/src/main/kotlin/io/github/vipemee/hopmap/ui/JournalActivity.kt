package io.github.vipemee.hopmap.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.card.MaterialCardView
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.DaySummary
import io.github.vipemee.hopmap.days.DaysRepository
import io.github.vipemee.hopmap.days.JournalPreview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** U1: the bottom bar shared by the two screens, Map and Journal. */
internal object JournalBar {
    /** Selects [selected] without firing the listener, then makes a tap on the other entry switch screens. */
    fun bind(activity: Activity, bar: BottomNavigationView, selected: Int) {
        bar.setOnItemSelectedListener(null)
        bar.selectedItemId = selected
        bar.setOnItemReselectedListener { }
        bar.setOnItemSelectedListener { item ->
            if (item.itemId != selected) {
                when (item.itemId) {
                    R.id.nav_journal -> activity.startActivity(Intent(activity, JournalActivity::class.java))
                    R.id.nav_map -> activity.startActivity(
                        Intent(activity, MapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    )
                }
            }
            false // the selection only moves when the other screen is really shown
        }
    }
}

/**
 * U1: the Journal, second screen. Three big cards (Trace, Days, Stats), each with one live line from the day summaries.
 * Trace goes back to the Map with the trace layer on; Days and Stats open above this screen (Back returns here).
 * The last opened card takes the focus again (a plain, non-secret preference).
 */
class JournalActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private class Card(val key: String, val view: MaterialCardView, val hint: TextView, val titleRes: Int, val hintRes: Int)
    private val cards = ArrayList<Card>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.journal_title)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        addCard(list, "trace", R.string.journal_trace_title, R.string.journal_trace_hint) {
            startActivity(Intent(this, MapActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MapActivity.EXTRA_SHOW_TRACE, true))
        }
        addCard(list, "days", R.string.journal_days_title, R.string.journal_days_hint) { startActivity(Intent(this, DaysActivity::class.java)) }
        addCard(list, "stats", R.string.journal_stats_title, R.string.journal_stats_hint) { startActivity(Intent(this, StatsActivity::class.java)) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = BottomNavigationView(this).apply { id = R.id.journal_bottom_bar; inflateMenu(R.menu.menu_bottom) }
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        JournalBar.bind(this, bar, R.id.nav_journal)
    }

    private fun addCard(parent: LinearLayout, key: String, titleRes: Int, hintRes: Int, open: () -> Unit) {
        val card = MaterialCardView(this).apply {
            isClickable = true; isFocusable = true
            minimumHeight = dp(96)
            radius = dp(12).toFloat()
            setOnClickListener {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST, key).apply()
                open()
            }
        }
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(16)) }
        inner.addView(TextView(this).apply {
            setText(titleRes); textSize = 22f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        inner.addView(TextView(this).apply {
            setText(hintRes); textSize = 14f
            setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        val live = TextView(this).apply {
            textSize = 16f; setPadding(0, dp(6), 0, 0); text = " "
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        inner.addView(live)
        card.addView(inner)
        card.contentDescription = getString(titleRes) // completed with the live line once it is known
        parent.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        cards += Card(key, card, live, titleRes, hintRes)
    }

    override fun onResume() {
        super.onResume()
        JournalBar.bind(this, findViewById(R.id.journal_bottom_bar), R.id.nav_journal)
        val last = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, null)
        cards.firstOrNull { it.key == last }?.view?.requestFocus()
        uiScope.launch {
            val days: List<DaySummary> = withContext(Dispatchers.IO) {
                try { DaysRepository.loadSummaries(SecureStore.daysStore(this@JournalActivity), DaysRepository.mergeTolMs(this@JournalActivity)) } catch (e: Exception) { emptyList() }
            }
            val today = LocalDate.now()
            for (c in cards) {
                val line = when (c.key) {
                    "trace" -> JournalPreview.trace(days, today)
                    "days" -> JournalPreview.days(days, today)
                    else -> JournalPreview.stats(days, today)
                }
                c.hint.text = line
                c.view.contentDescription = getString(R.string.journal_card_desc, getString(c.titleRes), getString(c.hintRes), line)
            }
        }
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val PREFS = "hopmap_ui"
        private const val KEY_LAST = "journal_last_card"
    }
}
