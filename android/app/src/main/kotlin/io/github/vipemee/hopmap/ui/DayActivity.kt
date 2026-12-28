package io.github.vipemee.hopmap.ui

import android.content.Intent
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.DaySummary
import io.github.vipemee.hopmap.days.DayText
import io.github.vipemee.hopmap.days.DayTimeline
import io.github.vipemee.hopmap.days.DaysRepository
import io.github.vipemee.hopmap.days.TimelineRow
import io.github.vipemee.hopmap.days.Trip
import io.github.vipemee.hopmap.store.TraceStore
import io.github.vipemee.hopmap.util.LogFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * D3-2, screens 2 and 3 of docs/DAYS-UX.md: the timeline of one day (stays and trips; a silent period is not drawn, OD-3), previous and
 * next day by buttons or swipe. FB4, FB5: a tap on a line opens its menu (show on map, export GPX...), touch and hold changes it: the
 * activity of a trip; the name of a place (kept on this phone only, used again at every later visit) or its removal, when it lies
 * between two trips of the same activity, which become one.
 */
class DayActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DATE = "date"
    }

    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val zone: ZoneId = ZoneId.systemDefault()
    private lateinit var store: TraceStore
    private lateinit var rows: LinearLayout
    private lateinit var heading: TextView
    private lateinit var prevBtn: Button
    private lateinit var nextBtn: Button
    private var days: List<DaySummary> = emptyList() // oldest first
    private var index = -1
    private var names: Map<Int, String> = emptyMap()
    private lateinit var swipe: GestureDetector

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
        prevBtn = Button(this).apply { text = "<"; contentDescription = getString(R.string.day_prev); setOnClickListener { go(-1) } }
        nextBtn = Button(this).apply { text = ">"; contentDescription = getString(R.string.day_next); setOnClickListener { go(1) } }
        heading = TextView(this).apply { textSize = 20f; gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        bar.addView(prevBtn, LinearLayout.LayoutParams(dp(56), dp(48)))
        bar.addView(heading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(nextBtn, LinearLayout.LayoutParams(dp(56), dp(48)))
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bar)
        root.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        swipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (Math.abs(dx) > dp(100) && Math.abs(dx) > 2 * Math.abs(dy) && Math.abs(vx) > 600) {
                    go(if (dx > 0) -1 else 1) // swipe right = the day before
                    return true
                }
                return false
            }
        })
        val wanted = intent.getStringExtra(EXTRA_DATE)
        uiScope.launch {
            val t0 = System.currentTimeMillis()
            val loaded = withContext(Dispatchers.IO) {
                val s = SecureStore.daysStore(this@DayActivity)
                Triple(s, DaysRepository.loadSummaries(s, DaysRepository.mergeTolMs(this@DayActivity)).sortedBy { it.date }, DaysRepository.placeNames(s))
            }
            store = loaded.first
            days = loaded.second
            names = loaded.third
            index = days.indexOfFirst { it.date == wanted }.takeIf { it >= 0 } ?: (days.size - 1)
            show()
            LogFile.log("Days", "day opened in ${System.currentTimeMillis() - t0} ms")
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::swipe.isInitialized) swipe.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.day_export_gpx).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        if (item.itemId == 1) { current()?.let { d -> exportGpx(d.trips, d.date) }; return true }
        return super.onOptionsItemSelected(item)
    }

    private fun current(): DaySummary? = days.getOrNull(index)

    private fun go(step: Int) {
        val n = index + step
        if (n < 0 || n >= days.size) return
        index = n
        show()
    }

    private fun show() {
        val d = current()
        prevBtn.isEnabled = index > 0
        nextBtn.isEnabled = index in 0 until days.size - 1
        rows.removeAllViews()
        if (d == null) { heading.text = ""; rows.addView(note(getString(R.string.day_nothing))); return }
        heading.text = DayText.dayTitle(d.date, LocalDate.now())
        title = DayText.dayTitle(d.date, LocalDate.now())
        // The day before is only used for the stay that carries over midnight (a day without summary: none).
        val before = days.firstOrNull { it.date == LocalDate.parse(d.date).minusDays(1).toString() }
        val tl = DayTimeline.rows(d, before, zone, names, DaysRepository.mergeTolMs(this))
        if (tl.isEmpty()) rows.addView(note(getString(R.string.day_nothing)))
        else rows.addView(note(getString(R.string.day_hint)).apply { textSize = 13f; setPadding(dp(16), dp(4), dp(16), dp(4)) })
        for (r in tl) rows.addView(rowView(r))
        d.steps?.takeIf { it > 0 }?.let { rows.addView(note(DayText.steps(it))) }
    }

    private fun note(text: String) = TextView(this).apply {
        this.text = text; textSize = 15f; setPadding(dp(16), dp(16), dp(16), dp(16))
        setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun rowView(r: TimelineRow): View {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            isClickable = true; isFocusable = true
            setBackgroundResource(selectableBackground())
        }
        val c = attrColor(com.google.android.material.R.attr.colorOnSurface)
        val trip = r.trip
        if (trip != null) {
            // FB5: the activity is a picture; a tick says that the user chose it (UI-A2: bold when it was a word).
            line.addView(ActivityDots.iconView(this, trip.mode), LinearLayout.LayoutParams(dp(28), dp(28)))
            if (DayText.tripBold(trip)) line.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = android.content.res.ColorStateList.valueOf(c)
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(4) })
            line.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
            line.contentDescription = DayText.tripSpoken(trip, zone)
        } else {
            line.addView(TextView(this).apply { text = r.left; textSize = 17f; setTextColor(c); setTypeface(typeface, android.graphics.Typeface.BOLD) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        line.addView(TextView(this).apply { text = r.right; textSize = 15f; setTextColor(c); gravity = Gravity.END; setPadding(dp(8), 0, 0, 0) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The same gestures on every line: a tap opens its menu, touch and hold changes it. TalkBack offers both, and each change by name.
        line.setOnClickListener { if (trip != null) tripCard(trip) else placeCard(r) }
        line.setOnLongClickListener { if (trip != null) pickActivity(trip, reopenCard = false) else changePlace(r); true }
        ViewCompat.replaceAccessibilityAction(line, AccessibilityActionCompat.ACTION_CLICK, getString(R.string.day_menu), null)
        if (trip != null) {
            ViewCompat.replaceAccessibilityAction(line, AccessibilityActionCompat.ACTION_LONG_CLICK, getString(R.string.act_change), null)
            ViewCompat.addAccessibilityAction(line, getString(R.string.act_change)) { _, _ -> pickActivity(trip, reopenCard = false); true }
        } else for ((label, action) in placeChanges(r)) ViewCompat.addAccessibilityAction(line, label) { _, _ -> action(); true }
        return line
    }

    /** What can be changed of the place of a line. */
    private fun placeChanges(r: TimelineRow): List<Pair<String, () -> Unit>> = listOfNotNull(
        r.place?.let { id -> getString(R.string.place_rename_action) to { renamePlace(id) } },
        getString(R.string.place_remove_action) to {
            val s = r.removable
            if (s != null) removePlace(s, true)
            else com.google.android.material.snackbar.Snackbar.make(rows, R.string.place_not_removable, com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
        },
    )

    private fun changePlace(r: TimelineRow) {
        val changes = placeChanges(r)
        AlertDialog.Builder(this).setTitle(r.left)
            .setItems(changes.map { it.first }.toTypedArray()) { _, which -> changes[which].second() }
            .setNegativeButton(R.string.place_rename_cancel, null).show()
    }

    /** The menu of a place, as [tripCard] for a trip. */
    private fun placeCard(r: TimelineRow) {
        val sheet = BottomSheetDialog(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(24)) }
        box.addView(TextView(this).apply { text = r.left; textSize = 20f; setTypeface(typeface, android.graphics.Typeface.BOLD) })
        box.addView(TextView(this).apply { text = r.right; textSize = 16f; setPadding(0, dp(8), 0, dp(12)) })
        val actions = listOf<Pair<String, () -> Unit>>(getString(R.string.trip_show_map) to { showOnMap(r.fromMs, r.toMs, r.left, r.place) }) + placeChanges(r)
        for ((label, action) in actions) box.addView(
            Button(this).apply { text = label; setOnClickListener { sheet.dismiss(); action() } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { bottomMargin = dp(8) },
        )
        sheet.setContentView(ScrollView(this).apply { addView(box) })
        sheet.show()
    }

    /** OF-C10: the place goes and the two trips around it are one, or it comes back ([removed] false). The stored day keeps both. */
    private fun removePlace(s: io.github.vipemee.hopmap.days.Stay, removed: Boolean) {
        val d = current() ?: return
        uiScope.launch {
            val n = withContext(Dispatchers.IO) { DaysRepository.setStayRemoved(this@DayActivity, store, d.date, s.start, removed) } ?: return@launch
            days = days.map { if (it.date == n.date) n else it }
            show()
            if (removed) com.google.android.material.snackbar.Snackbar.make(rows, R.string.place_removed, com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                .setAction(R.string.place_removed_undo) { removePlace(s, false) }.show()
        }
    }

    private fun showOnMap(fromMs: Long, toMs: Long, label: String, place: Int? = null) {
        val i = Intent(this, MapActivity::class.java)
            .putExtra(MapActivity.EXTRA_FROM_MS, fromMs).putExtra(MapActivity.EXTRA_TO_MS, toMs)
            .putExtra(MapActivity.EXTRA_LABEL, label)
        if (place == null) { startActivity(i); return }
        uiScope.launch {
            withContext(Dispatchers.IO) { runCatching { DaysRepository.placeCentre(store, place) }.getOrNull() }
                ?.let { i.putExtra(MapActivity.EXTRA_PLACE_LAT, it[0]).putExtra(MapActivity.EXTRA_PLACE_LON, it[1]) }
            startActivity(i)
        }
    }

    private fun renamePlace(id: Int) {
        val input = EditText(this).apply { hint = getString(R.string.place_rename_hint); setText(names[id] ?: ""); setSingleLine() }
        val pad = dp(20)
        val box = LinearLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        AlertDialog.Builder(this).setTitle(R.string.place_rename_title).setView(box)
            .setPositiveButton(R.string.place_rename_save) { _, _ ->
                val name = input.text.toString()
                uiScope.launch {
                    names = withContext(Dispatchers.IO) { DaysRepository.renamePlace(store, id, name); DaysRepository.placeNames(store) }
                    show()
                }
            }
            .setNegativeButton(R.string.place_rename_cancel, null).show()
    }

    private fun tripCard(t: Trip) {
        val sheet = BottomSheetDialog(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(24)) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // D6-2: the activity label is the control (no extra button): a tap opens the list of activities.
        head.addView(TextView(this).apply {
            text = DayText.tripLabel(t); textSize = 20f; setTypeface(typeface, if (DayText.tripBold(t)) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL) // UI-A2
            minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0)
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            if (!t.gapOnly) ActivityDots.mark(this, t.mode)
            setOnClickListener { sheet.dismiss(); pickActivity(t, reopenCard = true) }
        })
        head.addView(TextView(this).apply {
            text = DayText.time(t.start, zone) + " - " + DayText.time(t.end, zone); textSize = 18f
        })
        box.addView(head)
        val numbers = TextView(this).apply { text = DayText.tripNumbers(t); textSize = 16f; setPadding(0, dp(8), 0, dp(12)); minimumHeight = dp(48); gravity = Gravity.CENTER_VERTICAL }
        var detail = false
        // The speeds (typical, fast, slow; never a maximum) only when the owner taps the numbers.
        numbers.setOnClickListener { detail = !detail; numbers.text = if (detail) DayText.tripSpeeds(t) else DayText.tripNumbers(t) }
        box.addView(numbers)
        if (t.parts > 1) box.addView(TextView(this).apply { text = resources.getQuantityString(R.plurals.trip_merged, t.parts, t.parts); textSize = 14f; alpha = 0.7f; setPadding(0, 0, 0, dp(8)) })
        // OF-C10: a removed place can always be brought back from the trip that covers it.
        for (s in current()?.hiddenStays.orEmpty()) if (s.start > t.start && s.end < t.end) box.addView(Button(this).apply {
            text = getString(R.string.place_restore, names[s.place] ?: getString(R.string.place_unnamed, s.place), DayText.time(s.start, zone) + " - " + DayText.time(s.end, zone))
            setOnClickListener { sheet.dismiss(); removePlace(s, false) }
        })
        val mapBtn = Button(this).apply { text = getString(R.string.trip_show_map); setOnClickListener { sheet.dismiss(); showOnMap(t.start, t.end, DayText.tripLabel(t)) } }
        val gpxBtn = Button(this).apply { text = getString(R.string.trip_export_gpx); setOnClickListener { sheet.dismiss(); exportGpx(listOf(t), null) } }
        val backBtn = Button(this).apply {
            text = getString(R.string.ret_go_back)
            setOnClickListener {
                sheet.dismiss()
                startActivity(Intent(this@DayActivity, ReturnActivity::class.java).putExtra(ReturnActivity.EXTRA_FROM_MS, t.start).putExtra(ReturnActivity.EXTRA_TO_MS, t.end).putExtra(ReturnActivity.EXTRA_LABEL, DayText.tripLabel(t)))
            }
        }
        box.addView(mapBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))
        box.addView(gpxBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(8) })
        if (!t.gapOnly) box.addView(backBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(8) })
        sheet.setContentView(ScrollView(this).apply { addView(box) }) // landscape, large fonts
        sheet.show()
    }

    /**
     * D6-2: the list of activities, one tap each. The choice is stored as mode_user (the app's guess stays in the trip) and
     * counts in every statistic, the GPX track name and the trip rows; "Use the app's guess" takes it back.
     */
    private fun pickActivity(t: Trip, reopenCard: Boolean) {
        val d = current() ?: return
        val modes = io.github.vipemee.hopmap.days.ActivityStyle.pickerModes
        val labels = ArrayList(modes.map { DayText.modeLabel(it) })
        val values = ArrayList<String?>(modes)
        if (t.modeUser != null) { labels.add(getString(R.string.act_pick_guess)); values.add(null) }
        // U3: each activity carries its picture in its family colour, as in the rows; "Use the app's guess" has none.
        val adapter = object : android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                val m = values[position]
                if (m != null) ActivityDots.mark(v, m) else v.setCompoundDrawablesRelative(null, null, null, null)
                return v
            }
        }
        AlertDialog.Builder(this).setTitle(R.string.act_pick_title)
            .setAdapter(adapter) { _, which ->
                val chosen = values[which]
                uiScope.launch {
                    val n = withContext(Dispatchers.IO) { DaysRepository.setTripMode(this@DayActivity, store, d.date, t.id, chosen) } ?: return@launch
                    days = days.map { if (it.date == n.date) n else it }
                    show()
                    if (reopenCard) n.trips.firstOrNull { it.id == t.id }?.let { tripCard(it) }
                }
            }
            .setNegativeButton(R.string.place_rename_cancel, null).show()
    }

    /** D4: GPX of the given trips through the system share sheet (no network). */
    private fun exportGpx(trips: List<Trip>, dayDate: String?) {
        // D9: the shared waiting indicator; reading the trace and writing the file stay off the main thread.
        TaskProgress(this, uiScope).run(R.string.progress_gpx, work = {
            val p = SecureStore.loadDayParams(this@DayActivity)
            val res = io.github.vipemee.hopmap.days.DaysGpx.gpxForTrips(store, trips, { DayText.modeLabel(it.mode) }, p, zone)
            if (res.tracks == 0) null else {
                val base = dayDate ?: java.time.Instant.ofEpochMilli(trips.first().start).atZone(zone).toLocalDate().toString()
                val dir = File(cacheDir, "exports").apply { mkdirs() }
                dir.listFiles { f -> f.name.endsWith(".gpx") }?.forEach { it.delete() }
                res to File(dir, "hopmap-$base-${System.currentTimeMillis() % 100000}.gpx").also { it.writeText(res.xml, Charsets.UTF_8) }
            }
        }, onDone = { done ->
            if (done == null) { Toast.makeText(this@DayActivity, R.string.gpx_nothing, Toast.LENGTH_LONG).show(); return@run }
            val (res, file) = done
            if (res.parts > res.tracks) Toast.makeText(this@DayActivity, getString(R.string.gpx_parts, res.parts), Toast.LENGTH_LONG).show()
            val uri = FileProvider.getUriForFile(this@DayActivity, "io.github.vipemee.hopmap.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/gpx+xml"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.trip_export_gpx)))
        })
    }
}
