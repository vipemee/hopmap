package io.github.vipemee.hopmap.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.doOnPreDraw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.GroupPositions
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.hopmap.group.HopMapHost
import io.github.vipemee.pond.ui.AnimalStyles
import io.github.vipemee.pond.ui.GroupsActivity
import io.github.vipemee.hopmap.days.DaysRepository
import io.github.vipemee.hopmap.databinding.ActivityMapBinding
import io.github.vipemee.hopmap.location.LocationForegroundService
import io.github.vipemee.hopmap.location.RecordingControl
import io.github.vipemee.hopmap.location.RecordingPolicy
import io.github.vipemee.hopmap.sync.PositionOutbox
import io.github.vipemee.hopmap.sync.SoloSync
import io.github.vipemee.hopmap.sync.SyncScheduler
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.Marker
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.annotations.Polygon
import org.maplibre.android.annotations.PolygonOptions
import org.maplibre.android.annotations.Polyline
import org.maplibre.android.annotations.PolylineOptions
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import java.util.Locale

/**
 * App home screen (launcher): the map of the group's positions.
 *
 * - Header: sharing status chip + menu (manage the group, account, settings).
 * - Highly visible floating button at the bottom right to start/stop location sharing.
 * - The group's positions (MLS-decrypted) are synced on open and every
 *   20 s (setting) while the screen is visible, then redrawn on the map.
 */
class MapActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MapActivity"
        private const val SRC_TRACE_HEAT = "trace-heat"
        private const val SRC_TRACE_LINK = "trace-link"
        private const val LYR_TRACE_HEAT = "trace-heat-line"
        private const val LYR_TRACE_LINK = "trace-link-line"
        private const val SRC_TRACE_DETAIL = "trace-detail"
        private const val LYR_TRACE_DETAIL = "trace-detail-line"
        private const val SRC_TRACE_GAPS = "trace-gaps"
        private const val LYR_TRACE_GAPS = "trace-gaps-line"
        private const val SRC_TRACE_STAYS = "trace-stays"
        private const val LYR_TRACE_STAYS = "trace-stays-circle"
        private const val SRC_TRACE_ARCS = "trace-arcs"
        private const val LYR_TRACE_ARCS = "trace-arcs-line"
        private const val SRC_TRACE_PADS = "trace-pads"
        private const val LYR_TRACE_PADS = "trace-pads-circle"
        private const val LYR_TRACE_STAY_PADS = "trace-stay-pads-circle"

        /** D3: show only the trace between these two times (epoch ms), opened from the Days screens. */
        const val EXTRA_FROM_MS = "range_from_ms"
        const val EXTRA_TO_MS = "range_to_ms"
        const val EXTRA_LABEL = "range_label"

        /** OF-C4: Stats, "All": the whole trace. */
        const val EXTRA_SHOW_TRACE = "show_trace"

        /** OF-C5: true when the trace was asked from Stats, else it comes from a day (only the words of the button change). */
        const val EXTRA_FROM_STATS = "from_stats"

        /** OF-C3: the centre of the place asked for, in case the period holds no point of its own. */
        const val EXTRA_PLACE_LAT = "place_lat"
        const val EXTRA_PLACE_LON = "place_lon"
    }

    /** D3: when set, the trace mode shows only this time range; the live button clears it. */
    private var rangeFromMs = 0L
    private var rangeToMs = 0L

    private lateinit var binding: ActivityMapBinding
    private lateinit var mapView: org.maplibre.android.maps.MapView
    private val dav = WebDavClient()
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var pollJob: Job? = null

    private var map: MapLibreMap? = null
    private val markers = mutableListOf<Marker>()

    /** ST1: the status of THIS phone, shown only in the popup of its own marker (and as a badge when it is a problem). */
    private var ownMarker: Marker? = null
    private var ownSnippetBase = ""
    private var ownStatusText: String? = null
    private var ownStatusBadge = false
    private var ownWarningKey: String? = null // F2: key of the current own warning, for the Dismiss action
    private var drawnOwnStyle = -1

    /** One line of the "Phones and people" panel: a device shown (or hidden) on the map. */
    private data class DeviceRow(val key: String, val styleIdx: Int, val ll: LatLng, val ts: Long, val label: String, val account: String, val presence: () -> String?)
    private val deviceRows = mutableListOf<DeviceRow>()
    private var hiddenDevices: Set<String> = emptySet()
    private var lastPoints: JSONArray = JSONArray()

    /** FW: the bubble of a tapped group member; the members on the map by marker id; true once the groups were read since the screen came back. */
    private var bubble: MemberBubble? = null
    private val members = LinkedHashMap<Long, MemberBubble.Member>()
    @Volatile private var groupsRead = false

    private fun memberBubble(): MemberBubble = bubble ?: MemberBubble(
        this, binding.mapContainer.parent as android.widget.FrameLayout, { map },
        { update, zoom, done ->
            moveMap(TraceCamera.Move.USER_ASKED, "a member moved out of sight", zoom, update, animate = true, then = object : MapLibreMap.CancelableCallback {
                override fun onCancel() = done()
                override fun onFinish() = done()
            })
        },
        { formatLocalMs(it) },
    ).also { bubble = it }

    /** FW: a tap on a group member (its icon, or its line in the list): the bubble, and the request for fresh positions if none is running. */
    private fun openBubble(member: MemberBubble.Member) {
        val group = GroupSync.active(this) ?: return
        val canAsk = SecureStore.isGroupSharingEnabled(this, group.id)
        map?.deselectMarkers()
        camera.userGesture() // the map stays on the member: it no longer follows this phone (the focus button does again)
        val opened = memberBubble().open(
            member, groupsRead, canAsk,
            io.github.vipemee.hopmap.auth.MvSettings.ms(this, io.github.vipemee.hopmap.auth.MvSettings.MAP_FRESH_S),
            io.github.vipemee.hopmap.auth.MvSettings.ms(this, io.github.vipemee.hopmap.auth.MvSettings.MAP_WAIT_S),
        )
        uiScope.launch(Dispatchers.IO) {
            val asked = if (canAsk) GroupSync.requestWatch(this@MapActivity) else GroupSync.Asked.NOT_SHARING
            LogFile.log(TAG, "member bubble opened: $opened request=${asked.id}") // R3: state and ages only
        }
    }

    private fun showPhonesPanel() {
        val gid = GroupSync.active(this)?.id ?: ""
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this).setTitle(R.string.phones_title).setView(android.widget.ScrollView(this).apply { addView(box) }) // R6: a long list or a large font
            .setPositiveButton(android.R.string.ok, null).create()
        if (deviceRows.isEmpty()) {
            box.addView(TextView(this).apply { setText(R.string.phones_none) })
        }
        for (row in deviceRows) {
            val line = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            line.addView(ImageView(this).apply {
                setImageBitmap(AnimalStyles.bitmap(row.styleIdx, resources.displayMetrics.density * 1.2f))
                contentDescription = row.label
            })
            val label = TextView(this).apply {
                // SB: a member whose phone still reports is not shown with the age of its position.
                text = row.label + (row.presence()?.let { "\n" + it } ?: lastSeenLabel(row.ts)?.let { " · $it" } ?: "") + "\n" + row.account
                setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
                setOnClickListener {
                    moveMap(TraceCamera.Move.USER_ASKED, "phone tapped", 16.0, CameraUpdateFactory.newLatLngZoom(row.ll, 16.0), animate = true)
                    dialog.dismiss()
                    // FW: markers cannot be reached with TalkBack, the list opens the same bubble.
                    members.values.firstOrNull { it.key == row.key }?.let { openBubble(it) }
                }
            }
            line.addView(label, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(androidx.appcompat.widget.SwitchCompat(this).apply {
                isChecked = row.key !in hiddenDevices
                contentDescription = getString(R.string.phones_show)
                setOnCheckedChangeListener { _, on ->
                    val h = SecureStore.loadHiddenDevices(this@MapActivity, gid).toMutableSet()
                    if (on) h.remove(row.key) else h.add(row.key)
                    SecureStore.saveHiddenDevices(this@MapActivity, gid, h)
                    drawPoints(lastPoints)
                }
            })
            box.addView(line)
        }
        dialog.show()
    }
    private val polygons = mutableListOf<Polygon>()
    private val lines = mutableListOf<Polyline>()
    /** U9, OF-C3: trace or live mode, and who may move the map. */
    private val camera = TraceCamera()
    private val traceMode: Boolean get() = camera.inTrace

    /** Last published own position (anchor of auto-follow). */
    private var lastOwnLatLng: LatLng? = null

    override fun onDestroy() {
        uiScope.cancel()
        // Native MapLibre resources leak on every rotation/recreate without this.
        if (::mapView.isInitialized) mapView.onDestroy()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LogFile.init(this)

        // Startup state reads (EncryptedSharedPreferences) are done OFF the main thread
        // below (StrictMode/ANR): freshInstall etc. are computed in the IO block at the end.

        binding = ActivityMapBinding.inflate(layoutInflater)
        setContentView(binding.root)
        readTraceIntent(intent)
        explainOldLink(intent)

        // Init the native SDK + create the MapView only AFTER the first frame is drawn:
        // MapLibre's native-lib load reads tens of MB from the APK on the main thread and
        // blocked onCreate long enough to trigger "App not responding" at startup.
        binding.mapContainer.doOnPreDraw {
            MapLibre.getInstance(this)
            mapView = org.maplibre.android.maps.MapView(this)
            binding.mapContainer.addView(mapView)
            mapView.onCreate(savedInstanceState)
            // Created after the first frame: onStart/onResume already ran without it —
            // replay the lifecycle calls it missed.
            val st = lifecycle.currentState
            if (st.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) mapView.onStart()
            if (st.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) mapView.onResume()
            initMap()
        }

        // NOTE: no SecureStore (EncryptedSharedPreferences = Keystore disk I/O) on the main
        // thread here — the one-time migration and the onboarding check run in the IO block
        // below (they caused the "App not responding" ANR, see hopmap.log StrictMode entries).

        stepsChip = StepsChip(this, binding.tvStepsChip, uiScope)
        binding.tvStepsChip.setOnClickListener {
            startActivity(Intent(this, DayActivity::class.java).putExtra(DayActivity.EXTRA_DATE, java.time.LocalDate.now().toString()))
        }
        binding.fabShare.setOnClickListener { toggleSharing() }
        binding.tvRecordingOff.setOnClickListener { toggleSharing() }
        // Two separate mode buttons: live position (refresh + focus) and trace.
        binding.fabFocus.setOnClickListener { showLive() }
        // OF-C5: this button is only there while a trace is displayed; it goes back to where the trace was asked (the day, the stats).
        binding.fabTrace.contentDescription = getString(if (intent.getBooleanExtra(EXTRA_FROM_STATS, false)) R.string.trace_back_stats else R.string.trace_back_day)
        binding.fabTrace.setOnClickListener { if (openedForTrace) finish() else showLive() }
        binding.fabPhones.setOnClickListener { showPhonesPanel() }
        JournalBar.bind(this, binding.bottomBar, R.id.nav_map)
        binding.btnFindMoment.setOnClickListener { findMoment() }
        binding.btnHopPrev.setOnClickListener { hopTrace(-1) }
        binding.btnHopNext.setOnClickListener { hopTrace(1) }
        setupCar()
        updateFabUi()
        updateShareUi()

        // All startup state reads (EncryptedSharedPreferences = disk+Keystore) run on IO,
        // never on the main thread (StrictMode violations / ANR); UI decisions hop back to main.
        uiScope.launch(Dispatchers.IO) {
            // First launch (no Murena account): the map still opens (ADR 15)
            // with the device's current position.
            val freshInstall = SecureStore.loadAccount(this@MapActivity) == null
            val welcomeShown = SecureStore.isWelcomeShown(this@MapActivity)
            val sharing = SecureStore.loadSharingActive(this@MapActivity)
            val helpShown = SecureStore.loadHelpTourShown(this@MapActivity)
            // One-time trace migration is disk+CPU work: IO too.
            migrateFilteredTraceOnce()
            // Periodic background sync alarm + foreground service restart
            // if sharing was active when the app closed.
            SyncScheduler.enqueue(this@MapActivity)
            // Startup check of the settings required for background operation
            // (reads SecureStore: IO thread).
            val onboardingDismissed = SecureStore.loadOnboardingDismissed(this@MapActivity)
            withContext(Dispatchers.Main) {
                if (!onboardingDismissed && helpShown && !openedForTrace) OnboardingChecker.maybePrompt(this@MapActivity)
                sharingActive = sharing
                if (freshInstall && !openedForTrace) {
                    if (!welcomeShown) {
                        // True first launch only: the tour explains first and asks for the permissions itself (OF-D1).
                        SecureStore.setWelcomeShown(this@MapActivity)
                    } else {
                        // Local-only user who already dismissed the welcome: never auto-start
                        // recording again (an explicit OFF must survive relaunches).
                        drawLastKnown()
                    }
                }
                // Guided tour, shown once.
                if (!helpShown && !openedForTrace) startTour()
                if (sharing) {
                    LocationForegroundService.start(this@MapActivity, io.github.vipemee.hopmap.location.ServiceStartCause.APP_OPEN)
                }
                updateShareUi()
            }
        }
    }

    /**
     * One-time migration: replays the display policy over the RAW history (time-ordered)
     * and rebuilds the FILTERED trace = the sequence of points that were the displayed
     * "current position" at their time.
     */
    private fun migrateFilteredTraceOnce() {
        if (SecureStore.loadFilteredTraceRebuilt(this)) return
        SecureStore.saveFilteredTraceRebuilt(this, true)
        try {
            val raw = SecureStore.loadOwnTraceRaw(this)
            if (raw.length() == 0) return
            val pts = (0 until raw.length())
                .map { raw.optJSONObject(it) ?: return@map null }
                .filterNotNull()
                .filter { !it.isNull("geometry") } // skip trace events (wake-ups, movement changes…)
                .sortedBy { it.optJSONObject("properties")?.optString("timestamp", "") ?: "" }
            val filtered = JSONArray()
            var prev: String? = null
            for (p in pts) {
                val gj = p.toString()
                if (prev != null && io.github.vipemee.hopmap.location.PositionPolicy.keepPrevious(this@MapActivity, prev, gj)) {
                    // Kept: re-stamp the last displayed point with the replaced fix's datetime.
                    if (filtered.length() > 0) {
                        val restamped = io.github.vipemee.hopmap.location.PositionPolicy.displayedCurrent(this@MapActivity, prev, gj)
                        filtered.put(filtered.length() - 1, JSONObject(restamped))
                    }
                } else {
                    filtered.put(JSONObject(gj))
                    prev = gj
                }
            }
            SecureStore.saveOwnTrace(this, filtered)
            LogFile.log(TAG, "filtered trace rebuilt from raw history: ${filtered.length()} / ${pts.size} points kept")
        } catch (e: Exception) {
            LogFile.log(TAG, "migrateFilteredTraceOnce error: ${e.message}")
        }
    }

    /**
     * Shows the last known position immediately (without waiting for GPS).
     * lastKnown() can block up to a few seconds (Tasks.await on the fused provider),
     * so it MUST NOT run on the main thread (ANR): the lookup runs on IO, the drawing
     * hops back to the main thread.
     */
    /**
     * F8: what the map may show as "my position": the last DEFINITIVE position (the one that
     * passed the acceptance rule, stored with the trace). The system's last-known fix is only a
     * fallback when we have none yet, and only if it is precise enough (never a coarse circle).
     */
    private fun definitiveOwnFeature(): String? {
        SecureStore.loadOwnLastPosition(this)?.let { return it }
        val loc = io.github.vipemee.hopmap.location.LocationProvider.lastKnown(this) ?: return null
        if (!loc.hasAccuracy() || loc.accuracy > SecureStore.loadMaxAccuracyM(this)) return null
        return definitiveForDisplay(io.github.vipemee.hopmap.location.LocationProvider.buildGeoJson(loc))
    }

    /** A fresh fix may be displayed only if the acceptance rule passes (evaluated, not recorded). */
    private fun definitiveForDisplay(feature: String): String? {
        val verdict = io.github.vipemee.hopmap.location.PositionGate.check(this, feature, commit = false)
        return if (verdict.accepted) feature else SecureStore.loadOwnLastPosition(this)
    }

    /**
     * FB1: everyone the map knows, from this phone's memory only: the positions of the group already read, and this phone's own.
     * Drawing this phone alone made the others disappear until the next reading.
     */
    private fun lastKnownPoints(own: String? = definitiveOwnFeature()): JSONArray {
        val group = GroupSync.active(this) ?: return JSONArray().also { a -> own?.let { a.put(JSONObject(it)) } }
        val points = GroupSync.positions(this, group)
        if (own != null && SecureStore.loadOwnLastPosition(this) == null) points.put(JSONObject(own))
        return points
    }

    private fun drawLastKnown() {
        uiScope.launch(Dispatchers.IO) {
            val own = definitiveOwnFeature()
            val points = lastKnownPoints(own)
            if (points.length() == 0) return@launch
            withContext(Dispatchers.Main) {
                drawPoints(points)
                val c = JSONObject(own ?: return@withContext).getJSONObject("geometry").getJSONArray("coordinates")
                lastOwnLatLng = LatLng(c.getDouble(1), c.getDouble(0))
                moveMap(TraceCamera.Move.FOLLOW_OWN, "last known position", 15.0, CameraUpdateFactory.newLatLngZoom(lastOwnLatLng!!, 15.0)) // U9: never in trace mode
            }
        }
    }

    // --- Menu: paste an invite link, manage the group, settings ---

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_map, menu)
        // The account entry is always visible (person icon): it opens the account/login
        // screen whether signed in or not.
        return true
    }

    // --- OF-D1: guided tour ---

    private val tourLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) binding.root.post { showCoachMarks() } else drawLastKnown()
    }

    private fun startTour() = tourLauncher.launch(Intent(this, TourActivity::class.java))

    /** Second half of the tour: the real buttons of this screen, one at a time. */
    private fun showCoachMarks() {
        if (isFinishing || isDestroyed) return
        if (traceMode) showLive()
        CoachMarks.start(this, listOf(
            CoachMarks.Mark(binding.fabShare, R.string.coach_record, live = true),
            CoachMarks.Mark(binding.llStatusIcons, R.string.coach_status, live = true),
            CoachMarks.Mark(binding.fabFocus, R.string.coach_live),
            CoachMarks.Mark(binding.fabPhones, R.string.coach_people),
            CoachMarks.Mark(binding.bottomBar, R.string.coach_journal),
            CoachMarks.Mark(null, R.string.coach_menu),
        ))
    }

    /** OF-C8: "Warnings" is in the menu only while something is wrong, also when its message was hidden on the map. */
    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_warnings)?.isVisible = ownWarningKey != null
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_warnings -> {
                askDismissWarning()
                true
            }
            R.id.action_groups -> {
                startActivity(Intent(this, GroupsActivity::class.java))
                true
            }
            R.id.action_settings -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            }
            R.id.action_device -> {
                startActivity(Intent(this, AssociatedDeviceActivity::class.java))
                true
            }
            R.id.action_help -> {
                startTour()
                true
            }
            R.id.action_about -> {
                val versionName = try {
                    packageManager.getPackageInfo(packageName, 0).versionName
                } catch (e: Exception) {
                    "?"
                }
                val versionCode = try {
                    packageManager.getPackageInfo(packageName, 0).longVersionCode
                } catch (e: Exception) {
                    0L
                }
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle(R.string.menu_about)
                    .setMessage(getString(R.string.about_message, versionName, versionCode))
                    .setNeutralButton(R.string.desktop_get_title) { _, _ -> DesktopAppLinks.show(this) }
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    // --- Location sharing: floating button ---

    private val reqPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            LogFile.log(TAG, "permission result: $result")
            try {
                if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
                    LogFile.log(TAG, "fine location GRANTED, enabling sharing")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                        != PackageManager.PERMISSION_GRANTED
                    ) {
                        // API 29+: background location is requested separately.
                        LogFile.log(TAG, "requesting background location separately")
                        reqBackgroundLocation.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
                    }
                    sharingActive = true
                    // SecureStore = Keystore disk I/O: never on the main thread (ANR).
                    uiScope.launch(Dispatchers.IO) {
                        try {
                            RecordingControl.setActive(this@MapActivity, true, pendingStartCause)
                            pendingStartCause = RecordingPolicy.CAUSE_BUTTON
                            SyncScheduler.enqueue(this@MapActivity) // movement-based interval from the settings while sharing is active
                        } catch (e: Exception) {
                            LogFile.log(TAG, "post-grant IO failed: ${e.stackTraceToString()}")
                        }
                    }
                    LogFile.log(TAG, "starting foreground service")
                    try {
                        LocationForegroundService.start(this, io.github.vipemee.hopmap.location.ServiceStartCause.USER)
                    } catch (e: Exception) {
                        LogFile.log(TAG, "startForegroundService failed: ${e.stackTraceToString()}")
                    }
                    updateShareUi()
                    Toast.makeText(this, R.string.sharing_started_msg, Toast.LENGTH_LONG).show()
                    LogFile.log(TAG, "sharing enabled OK")
                } else {
                    LogFile.log(TAG, "location permission DENIED")
                    Toast.makeText(this, R.string.location_denied, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                // Never let the permission callback kill the activity: log the full trace.
                LogFile.log(TAG, "permission callback crashed: ${e.stackTraceToString()}")
                Toast.makeText(this, R.string.sharing_start_failed, Toast.LENGTH_LONG).show()
            }
        }

    private val reqBackgroundLocation =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { /* best effort */ }

    private var pendingStartCause = RecordingPolicy.CAUSE_BUTTON

    /**
     * Round button / banner. BF1-2: switching recording OFF asks for confirmation first
     * (owner answer bf-q1 = B in checklist.md).
     */
    private fun toggleSharing() {
        // Use the in-memory flag (loaded off-main-thread at startup): reading
        // SecureStore here would do Keystore disk I/O on the main thread (ANR).
        if (sharingActive) {
            // bf-q1 (owner, B): no dialog. Stop at once, then an 8 s UNDO snackbar.
            stopSharing(RecordingPolicy.CAUSE_BUTTON)
            com.google.android.material.snackbar.Snackbar.make(binding.root, R.string.recording_stopped_snackbar, 8_000)
                .setAction(R.string.recording_undo) {
                    pendingStartCause = RecordingPolicy.CAUSE_UNDO
                    startSharing()
                }
                .show()
            return
        }
        startSharing()
    }

    private fun stopSharing(cause: String) {
        if (sharingActive) {
            sharingActive = false
            // SecureStore = Keystore disk I/O: never on the main thread (ANR).
            uiScope.launch(Dispatchers.IO) {
                try {
                    RecordingControl.setActive(this@MapActivity, false, cause)
                    SyncScheduler.enqueue(this@MapActivity) // sharing off: cancels the background alarm
                    GroupSync.withdraw(this@MapActivity) // the groups do not keep showing a stale point
                } catch (e: Exception) {
                    LogFile.log(TAG, "stop-sharing IO failed: ${e.stackTraceToString()}")
                }
            }
            LocationForegroundService.stop(this)
            updateShareUi()
            Toast.makeText(this, R.string.sharing_stopped_msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun startSharing() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        reqPermissions.launch(perms.toTypedArray())
    }

    /** BF1-1: persistent warning while recording is off (since when), tap = turn on. */
    private fun updateRecordingBanner(active: Boolean) {
        if (!RecordingPolicy.bannerVisible(active)) {
            binding.tvRecordingOff.visibility = android.view.View.GONE
            return
        }
        uiScope.launch(Dispatchers.IO) {
            val stored = SecureStore.loadSharingActive(this@MapActivity)
            val since = SecureStore.loadRecordingOffSince(this@MapActivity)
            val whenText = if (since > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(since)) else getString(R.string.recording_off_unknown_since)
            withContext(Dispatchers.Main) {
                if (!sharingActive && !stored) {
                    binding.tvRecordingOff.text = getString(R.string.recording_off_banner, whenText)
                    binding.tvRecordingOff.visibility = android.view.View.VISIBLE
                }
            }
        }
    }

    private fun updateShareUi() {
        val active = sharingActive
        binding.fabShare.setImageResource(R.drawable.ic_my_location)
        binding.fabShare.backgroundTintList =
            ContextCompat.getColorStateList(this, if (active) R.color.sharing_on_color else R.color.sharing_off_color)
        binding.fabShare.contentDescription =
            getString(if (active) R.string.sharing_toggle_stop else R.string.sharing_toggle_start)
        updateRecordingBanner(active)
        updateStatusIcons()
    }

    /**
     * 3 small indicators at the top of the map: location available (permission +
     * provider on — tap to re-check), Murena account signed in, position shared
     * with at least one group. The MEANINGFUL icon is always shown (white on a dot);
     * the state is given by the dot color on the Okabe-Ito colorblind-safe palette
     * (blue #0072B2 = OK, orange #E69F00 = issue). Tap shows a detailed explanation.
     */
    private fun updateStatusIcons() {
        // The icon itself always stays; state is shown by SHAPE: filled dot when true,
        // grey dot + STRIKETHROUGH over the icon when false (colorblind-friendly, no color code).
        fun setStatus(iv: android.widget.ImageView, ok: Boolean, icon: Int, descOk: Int, descKo: Int) {
            if (ok) {
                iv.setImageResource(icon)
                iv.setColorFilter(android.graphics.Color.WHITE)
                iv.alpha = 1.0f
                iv.background = ContextCompat.getDrawable(this, R.drawable.status_dot_ok)
            } else {
                val base = ContextCompat.getDrawable(this, icon)!!
                val strike = ContextCompat.getDrawable(this, R.drawable.ic_strike)!!
                iv.setImageDrawable(android.graphics.drawable.LayerDrawable(arrayOf(base, strike)))
                iv.setColorFilter(android.graphics.Color.WHITE)
                iv.alpha = 0.75f
                iv.background = ContextCompat.getDrawable(this, R.drawable.status_dot_off)
            }
            iv.contentDescription = getString(if (ok) descOk else descKo)
        }

        val locOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED && run {
            val lm = getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lm.isLocationEnabled // master location switch
            } else {
                lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
            }
        }
        setStatus(binding.ivLoc, locOk, R.drawable.ic_my_location, R.string.status_loc, R.string.status_loc_off)
        binding.ivLoc.setOnClickListener {
            Toast.makeText(this, getString(if (locOk) R.string.status_tip_loc_on else R.string.status_tip_loc_off), Toast.LENGTH_LONG).show()
            if (!locOk) {
                reqPermissions.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    )
                )
            }
            updateStatusIcons()
        }

        // SecureStore = Keystore disk I/O: account/session loads go to IO, icons hop back to main.
        uiScope.launch(Dispatchers.IO) {
            val account = SecureStore.loadAccount(this@MapActivity)
            val shared = GroupSync.sharing(this@MapActivity)
            withContext(Dispatchers.Main) {
                val accountOk = account != null
                setStatus(binding.ivAccount, accountOk, R.drawable.ic_person, R.string.status_account, R.string.status_account_off)
                binding.ivAccount.setOnClickListener {
                    val a = account
                    val msg = if (a != null) {
                        this@MapActivity.getString(R.string.status_tip_account_on, a.login)
                    } else {
                        this@MapActivity.getString(R.string.status_tip_account_off)
                    }
                    Toast.makeText(this@MapActivity, msg, Toast.LENGTH_LONG).show()
                }

                val groupOk = shared.isNotEmpty()
                setStatus(binding.ivGroup, groupOk, R.drawable.ic_group, R.string.status_group, R.string.status_group_off)
                binding.ivGroup.setOnClickListener {
                    val msg = if (groupOk) {
                        this@MapActivity.getString(R.string.status_tip_group_on, shared.joinToString { it.name.ifEmpty { it.id.take(8) } })
                    } else {
                        this@MapActivity.getString(R.string.status_tip_group_off)
                    }
                    Toast.makeText(this@MapActivity, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // --- Position sync and display ---

    /** The screen is on top and asked to show another trace. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        explainOldLink(intent)
        if (!readTraceIntent(intent)) return
        if (map?.style?.isFullyLoaded == true) showTrace() else pendingTrace = true
    }

    /** An invitation link of an earlier version (hopmap://join). */
    private fun explainOldLink(intent: Intent) {
        if (intent.data?.scheme != "hopmap") return
        intent.data = null
        pointToGroups(R.string.old_link_title, R.string.old_link_text)
    }

    private fun pointToGroups(title: Int, text: Int, seen: () -> Unit = {}) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setTitle(title).setMessage(text)
            .setPositiveButton(io.github.vipemee.pond.R.string.pond_groups) { _, _ -> seen(); startActivity(Intent(this, GroupsActivity::class.java)) }
            .setNegativeButton(android.R.string.ok) { _, _ -> seen() }
            .setCancelable(false).show()
    }

    private var oldGroupsShown = false

    /** OF-C3: what to show (a part of the trace, or all of it); false when the intent asks for no trace. */
    private fun readTraceIntent(intent: Intent): Boolean {
        val from = intent.getLongExtra(EXTRA_FROM_MS, 0L)
        if (from <= 0L && !intent.getBooleanExtra(EXTRA_SHOW_TRACE, false)) return false
        rangeFromMs = from
        rangeToMs = intent.getLongExtra(EXTRA_TO_MS, 0L)
        val lat = intent.getDoubleExtra(EXTRA_PLACE_LAT, Double.NaN); val lon = intent.getDoubleExtra(EXTRA_PLACE_LON, Double.NaN)
        placeBox = if (lat.isNaN() || lon.isNaN()) null else doubleArrayOf(lat, lon, 0.0, 0.0)
        intent.getStringExtra(EXTRA_LABEL)?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
        pendingTrace = true
        openedForTrace = true
        return true
    }

    private var pendingTrace = false
    /** This screen was opened from Days or Stats to show a trace: its trace button and Back return there. */
    private var openedForTrace = false
    private lateinit var stepsChip: StepsChip

    override fun onResume() {
        super.onResume()
        JournalBar.bind(this, binding.bottomBar, R.id.nav_map)
        stepsChip.start()
        refreshCarButton()
        if (!traceMode && lastPoints.length() > 0 && SecureStore.loadOwnStyle(this) != drawnOwnStyle) drawPoints(lastPoints) // U7-2: a new choice in Settings shows at once
        if (::mapView.isInitialized) mapView.onResume()
        bubble?.resume()
        // SecureStore reads off the main thread.
        uiScope.launch(Dispatchers.IO) {
            SecureStore.forgetOldGroups(this@MapActivity) // normally done by the application already
            val sharing = SecureStore.loadSharingActive(this@MapActivity)
            // The groups of the account may be coming back: the server is being asked.
            if (HopMapHost.justSignedIn && !sharing) withTimeoutOrNull(SecureStore.loadMurenaHttpTimeoutMs(this@MapActivity)) {
                while (!GroupSync.known(this@MapActivity)) delay(100)
            }
            // A sign-in without a group starts recording the solo trace.
            val start = HopMapHost.justSignedIn && !sharing && GroupSync.known(this@MapActivity) && GroupSync.active(this@MapActivity) == null
            HopMapHost.justSignedIn = false
            val oldGroups = SecureStore.hasOldGroupsNotice(this@MapActivity)
            withContext(Dispatchers.Main) {
                sharingActive = sharing
                if (start) {
                    pendingStartCause = RecordingPolicy.CAUSE_AUTO_START
                    toggleSharing()
                }
                updateShareUi()
                if (oldGroups && !oldGroupsShown && !openedForTrace) {
                    oldGroupsShown = true
                    pointToGroups(R.string.old_groups_title, R.string.old_groups_text) { SecureStore.clearOldGroupsNotice(this@MapActivity) }
                }
            }
        }
        invalidateOptionsMenu()
        // No refreshPositions() here: returning from the menu must not yank the camera
        // back to the current position — the map poll (setting) below keeps data fresh.
        pollJob = uiScope.launch(Dispatchers.IO) {
            var first = true
            while (isActive) {
                // First pass right away (section 7, fix 2): opening the map must not wait a
                // whole poll interval before other members' positions are fetched.
                if (!first) delay(SecureStore.loadMapPollMs(this@MapActivity))
                first = false
                // F6: a group member who looks at the map asks the others for fast updates (renewed
                // about every 4 minutes); F10: the plain-words status of this phone.
                GroupSync.requestWatch(this@MapActivity)
                updateStatusLine()
                // Network sync and local trace redraw are decoupled: a sync failure must NOT
                // prevent the trace view from showing points recorded locally meanwhile.
                try {
                    // UI-A3b-11: in My trace the poll fetches nothing: its result (positions, this phone's own pos.bin) is only
                    // drawn in live mode, and uploads run on their own slots. The trace is redrawn below only when it changed.
                    val fresh = if (traceMode) JSONArray() else syncOnce()
                    if (!traceMode && fresh.length() > 0) {
                        withContext(Dispatchers.Main) { if (!traceMode) drawPoints(fresh) }
                    }
                    if (!openedForTrace && GroupSync.active(this@MapActivity) != null) withContext(Dispatchers.Main) { GroupCard.askToShare(this@MapActivity) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e // F3: a cancelled job (screen closed, mode switched) is no error
                } catch (e: Exception) {
                    LogFile.log(TAG, "poll sync: ${e.message}")
                }
                // Live update of the trace view: a new point recorded by the service cycle
                // (or a manual refresh) is added to the heatmap + timeline from the updated
                // filtered trace, without leaving/re-entering trace mode.
                if (traceMode) {
                    try {
                        redrawTrace()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e // F3: a cancelled job (screen closed, mode switched) is no error
                    } catch (e: Exception) {
                        LogFile.log(TAG, "poll trace redraw: ${e.message}")
                    }
                }
            }
        }
    }

    /**
     * F10 + F6 + ST1: computes the sentence about this phone (it is NOT shown on the map any more: only in the popup of the own
     * marker, plus a warning badge on it for a problem) and keeps the "someone is watching" chip, which stays visible on purpose.
     */
    private suspend fun updateStatusLine() {
        try {
            val now = System.currentTimeMillis()
            val st = io.github.vipemee.hopmap.sync.StatusPublisher.build(this, now)
            val sentence = io.github.vipemee.hopmap.sync.StatusSentence.compose(
                st, now, own = true, nextCheckMs = SecureStore.loadNextFixDueTs(this), checkedMs = SecureStore.loadLastCheckTs(this).takeIf { it > 0L } ?: SecureStore.loadLastCycleTs(this),
            )
            val text = renderSentence(sentence)
            // F2: a warning the owner dismissed stays hidden until the reason (or its start) changes.
            val warns = io.github.vipemee.hopmap.sync.StatusSentence.needsBadge(sentence)
            val dismissed = io.github.vipemee.hopmap.sync.GaspPolicy.dismissed(SecureStore.loadWarningDismissed(this), st.reason, st.reasonSince)
            val badge = warns && !dismissed
            val key = if (warns) io.github.vipemee.hopmap.sync.GaspPolicy.dismissKey(st.reason, st.reasonSince) else null
            val ws = io.github.vipemee.hopmap.sync.WatchMode.state(this)
            val banner = if (io.github.vipemee.hopmap.sync.WatchMode.active(this, now)) {
                getString(R.string.watch_banner, (SecureStore.loadWatchFixIntervalMs(this) / 1000).toInt(), formatClock(ws.leaseUntil))
            } else null
            withContext(Dispatchers.Main) {
                val badgeChanged = badge != ownStatusBadge
                val menuChanged = (key != null) != (ownWarningKey != null)
                ownWarningKey = key
                ownStatusText = text
                if (menuChanged) invalidateOptionsMenu()
                ownStatusBadge = badge
                // Only the transparency chip stays on the map; the status sentence does not.
                binding.tvStatusLine.text = banner ?: ""
                binding.tvStatusLine.visibility = if (banner != null && !traceMode) android.view.View.VISIBLE else android.view.View.GONE
                // TalkBack cannot reach markers: the map itself carries the sentence.
                binding.mapContainer.contentDescription = getString(if (badge) R.string.map_description_warning else R.string.map_description, text)
                if (badgeChanged && !traceMode && lastPoints.length() > 0) drawPoints(lastPoints) // the badge is part of the icon
                else ownMarker?.let { it.snippet = ownSnippetBase + if (badge) "\n" + getString(R.string.map_warning_prefix) + " " + text + "\n" + getString(R.string.map_warning_dismiss_hint) else "" }
            }
        } catch (e: Exception) {
            LogFile.log(TAG, "status line: ${LogFile.brief(e)}")
        }
    }

    /** ST1: the sentence of a group member from the `hopmap_status` of its position (the same rule as the viewer), or null when it has none. */
    private fun memberSentence(p: org.json.JSONObject?): io.github.vipemee.hopmap.sync.StatusSentence.Sentence? {
        val o = p?.optJSONObject("hopmap_status") ?: return null
        val st = io.github.vipemee.hopmap.sync.StatusReport.fromJson(o.toString()) ?: return null
        return io.github.vipemee.hopmap.sync.StatusSentence.compose(st, System.currentTimeMillis(), providerHint = p.optString("provider", "").ifEmpty { null })
    }

    /** SB: "Here, still for 35 min · checked 2 min ago" for a member at this moment, or null (see [MemberPresence]). */
    private fun presenceLine(f: JSONObject): Pair<MemberPresence.Kind, String>? {
        val p = f.optJSONObject("properties") ?: return null
        val st = p.optJSONObject("hopmap_status")?.let { io.github.vipemee.hopmap.sync.StatusReport.fromJson(it.toString()) } ?: return null
        val sentence = memberSentence(p) ?: return null
        val presence = MemberPresence.of(st, sentence) ?: return null
        val now = System.currentTimeMillis()
        val news = lastSeenLabel(RefreshWait.snapshot(f).stamp)
        val line = when (presence.kind) {
            MemberPresence.Kind.MOVING -> getString(R.string.presence_moving, lastSeenLabel(RefreshWait.snapshot(f).placeAt) ?: return null) // FB2: when it was measured, not when it was sent
            MemberPresence.Kind.PROBABLY_STILL -> getString(R.string.presence_probably_still, news ?: return null)
            MemberPresence.Kind.STILL -> {
                val since = presence.stillSinceMs
                val longest = (io.github.vipemee.hopmap.auth.MvSettings.get(this, io.github.vipemee.hopmap.auth.MvSettings.STILL_SINCE_MIN) * 60_000f).toLong()
                val asTime = MemberPresence.asStartTime(since, now, longest)
                val still = if (!asTime) {
                    val ms = (now - since).coerceAtLeast(0L)
                    if (ms >= 60_000L) getString(R.string.dur_min, ms / 60_000L) else getString(R.string.dur_sec, ms / 1000L)
                } else {
                    val zone = java.time.ZoneId.systemDefault()
                    fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
                    if (day(since) == day(now)) formatClock(since) else formatLocalMs(since)
                }
                val checked = lastSeenLabel(presence.checkedMs)
                if (checked != null) getString(if (asTime) R.string.presence_still_since else R.string.presence_still_for, still, checked)
                else getString(if (asTime) R.string.presence_still_since_news else R.string.presence_still_for_news, still, news ?: return null)
            }
        }
        // A check that did not get a GPS position is never passed off as one.
        return presence.kind to line + when (presence.checkSrc) {
            io.github.vipemee.hopmap.sync.CheckSource.COARSE -> " " + getString(R.string.presence_check_coarse)
            io.github.vipemee.hopmap.sync.CheckSource.NONE -> " " + getString(R.string.presence_check_none)
            else -> ""
        }
    }

    /** The word values of a status sentence are contract values: translated only here, for display. */
    private fun statusWord(v: String): String = when (v) {
        "network" -> getString(R.string.src_network)
        "fused" -> getString(R.string.src_fused)
        "approximate" -> getString(R.string.src_approximate)
        "still" -> getString(R.string.state_still)
        "moving" -> getString(R.string.state_moving)
        else -> v
    }

    private fun formatClock(ms: Long): String =
        java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(ms))

    private fun renderSentence(s: io.github.vipemee.hopmap.sync.StatusSentence.Sentence): String {
        val id = resources.getIdentifier(s.key, "string", packageName)
        if (id == 0) return ""
        val args = s.args.map {
            when (it) {
                is io.github.vipemee.hopmap.sync.StatusSentence.Arg.Time -> formatClock(it.ms)
                is io.github.vipemee.hopmap.sync.StatusSentence.Arg.Duration ->
                    if (it.ms >= 60_000L) getString(R.string.dur_min, it.ms / 60_000L) else getString(R.string.dur_sec, it.ms / 1000L)
                is io.github.vipemee.hopmap.sync.StatusSentence.Arg.Num -> it.n.toInt()
                is io.github.vipemee.hopmap.sync.StatusSentence.Arg.Text -> statusWord(it.s)
            }
        }
        return getString(id, *args.toTypedArray())
    }

    override fun onPause() {
        super.onPause()
        stepsChip.stop() // U4-2: the live step listener lives only while the Map is visible
        pollJob?.cancel()
        groupsRead = false
        bubble?.pause()
        if (::mapView.isInitialized) mapView.onPause()
    }

    /**
     * Manual refresh (toolbar button) or on open: first publishes the device's current position
     * (immediate update on the map), then re-syncs all
     * positions and redraws.
     */
    private fun refreshPositions() {
        // BF1-1: a refresh shows a fresh position even while recording is off: say so.
        if (!sharingActive) Toast.makeText(this, R.string.recording_off_refresh_msg, Toast.LENGTH_LONG).show()
        uiScope.launch(Dispatchers.IO) { SecureStore.logEvent(this@MapActivity, "manual_refresh") }
        // Show the last known position right away: the map zooms immediately
        // without waiting for the fresh GPS fix + the network sync below.
        drawLastKnown()
        updateStatusIcons() // refresh the top icons immediately (location switch etc.)
        uiScope.launch(Dispatchers.IO) {
            try {
                // 1. Current position published right away (offline: queue).
                // A manual refresh ALWAYS requests a fresh fix (never a cached last-known one).
                val lm = getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
                val locationOn = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && lm.isLocationEnabled
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !locationOn) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MapActivity, R.string.location_off_msg, Toast.LENGTH_LONG).show()
                        updateStatusIcons()
                    }
                }
                try {
                    // F8: coarse fixes received while waiting are NEVER drawn: the map keeps the
                    // last definitive position ("Refreshing..." in the title bar) and only moves
                    // once, to the accepted fix. Coarse ones go to the RAW trace verbatim.
                    setRefreshing(true)
                    val loc = io.github.vipemee.hopmap.location.LocationProvider.getFreshLocation(this@MapActivity) { prov ->
                        // The coarse provisional fix goes to the RAW trace verbatim.
                        try {
                            SecureStore.saveOwnTracePointRaw(
                                this@MapActivity,
                                io.github.vipemee.hopmap.location.LocationProvider.stampGeoJson(io.github.vipemee.hopmap.location.LocationProvider.buildGeoJson(prov), null, provisional = true),
                                SecureStore.loadUserRetentionDays(this@MapActivity),
                            )
                        } catch (e: Exception) {
                            LogFile.log(TAG, "raw provisional point: ${e.message}")
                        }
                    }
                    val geojson = io.github.vipemee.hopmap.location.LocationProvider.stampGeoJson(
                        io.github.vipemee.hopmap.location.LocationProvider.buildGeoJson(loc),
                        null,
                        movement = SecureStore.loadMovementClass(this@MapActivity),
                        steps = io.github.vipemee.hopmap.location.StepCounter.sampleDelta(this@MapActivity),
                    )
                    // F2 + F8: the shared acceptance rule decides whether this fix may become the
                    // displayed position, a filtered trace point and an upload.
                    val verdict = io.github.vipemee.hopmap.location.PositionGate.check(this@MapActivity, geojson)
                    val retentionDays = SecureStore.loadUserRetentionDays(this@MapActivity)
                    SecureStore.saveOwnTracePointRaw(this@MapActivity, io.github.vipemee.hopmap.location.PositionGate.markRaw(geojson, verdict), retentionDays)
                    val previous = SecureStore.loadOwnLastPosition(this@MapActivity)
                    run fix@{
                    if (!verdict.accepted) {
                        // Gap, not an invented point: keep the old position and say so.
                        val lastTs = previous?.let { formatLocalTs(io.github.vipemee.hopmap.location.PositionPolicy.displayTimestamp(JSONObject(it).optJSONObject("properties"))) }
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                this@MapActivity,
                                if (lastTs != null) getString(R.string.map_no_precise_position, lastTs) else getString(R.string.map_no_precise_position_none),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                        return@fix
                    }
                    val cc = JSONObject(geojson).getJSONObject("geometry").getJSONArray("coordinates")
                    lastOwnLatLng = LatLng(cc.getDouble(1), cc.getDouble(0))
                    // Display policy: keep the previous position as current if it is more
                    // accurate and lies inside the new fix's accuracy circle.
                    // If the previous point is kept (reused), it is stamped with the replaced
                    // (fresh) fix's datetime so the live display and the trace show it.
                    val current = if (verdict == io.github.vipemee.hopmap.location.PositionAcceptance.Verdict.ACCEPT) {
                        io.github.vipemee.hopmap.location.PositionPolicy.displayedCurrent(this@MapActivity, previous, geojson)
                    } else {
                        previous ?: geojson
                    }
                    // A manual refresh also updates the histories (like the background service):
                    // filtered point only if it becomes the current position.
                    if (verdict == io.github.vipemee.hopmap.location.PositionAcceptance.Verdict.ACCEPT) {
                        SecureStore.saveOwnLastPosition(this@MapActivity, current)
                        if (current != previous) {
                            SecureStore.saveOwnTracePoint(this@MapActivity, current, retentionDays)
                        }
                    } else {
                        SecureStore.saveOwnTracePoint(this@MapActivity, geojson, retentionDays)
                    }
                    val account = SecureStore.loadAccount(this@MapActivity)
                    // Account private folder: every position is recorded there (trace).
                    if (account != null) {
                        val base = dav.findAccountBase(
                            account.server,
                            io.github.vipemee.hopmap.webdav.DavCredentials.Account(account.login, account.appPassword),
                        )
                        val solo = SoloSync.prepare(this@MapActivity, dav, account, base, SecureStore.getOrCreateMemberId(this@MapActivity))
                        try {
                            solo.publishPosition(this@MapActivity, geojson, currentGeojson = current)
                        } catch (e: Exception) {
                            PositionOutbox.enqueue(this@MapActivity, geojson)
                        }
                    }
                    GroupSync.publish(this@MapActivity, current)
                    } // end of run fix@
                } catch (e: Exception) {
                    LogFile.log(TAG, "refresh: current position unavailable: ${e.message}")
                } finally {
                    setRefreshing(false)
                }
                // 2. Full re-sync + redraw. In trace mode, keep the trace view (heatmap +
                // timeline) — never yank the display back to live points; just refresh the trace.
                // The sync may fail (offline): the trace redraw below still runs from the
                // local cache — local storage is the primary store.
                val points = try {
                    syncOnce()
                } catch (e: Exception) {
                    LogFile.log(TAG, "refresh sync: ${e.message}")
                    lastKnownPoints()
                }
                if (traceMode) {
                    redrawTrace()
                }
                withContext(Dispatchers.Main) {
                    if (!traceMode) {
                        drawPoints(points)
                    }
                    updateStatusIcons() // re-check the location switch etc.
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // F3: a cancelled job (screen closed, mode switched) is no error
            } catch (e: Exception) {
                LogFile.log(TAG, "refreshPositions: ${e.message}")
            }
        }
    }

    private suspend fun syncOnce(): JSONArray {
        val failed = GroupSync.round(this@MapActivity)
        if (failed == null) groupsRead = true else LogFile.log(TAG, "sync of the groups: ${LogFile.brief(failed)}")
        GroupSync.active(this@MapActivity)?.let { return GroupSync.positions(this@MapActivity, it) }
        // Local-only mode (no account): the current position comes from the local cache.
        val account = SecureStore.loadAccount(this@MapActivity)
        if (account == null) {
            return SecureStore.loadOwnLastPosition(this@MapActivity)
                ?.let { JSONArray().put(JSONObject(it)) } ?: JSONArray()
        }
        val base = dav.findAccountBase(
            account.server,
            io.github.vipemee.hopmap.webdav.DavCredentials.Account(account.login, account.appPassword),
        )
        val solo = SoloSync.prepare(this@MapActivity, dav, account, base, SecureStore.getOrCreateMemberId(this@MapActivity))
        try {
            // Flushed raw points go to the history only — never overwrite the displayed position.
            PositionOutbox.flushBatched(this@MapActivity, SecureStore.loadFixedUploadBatchMax(this@MapActivity)) { pts -> solo.publishSlot(this@MapActivity, pts, null) } // MV5
        } catch (e: Exception) {
            LogFile.log(TAG, "flush outbox solo: ${e.message}")
        }
        // FB1: the later of the two; the file is only as recent as the last upload.
        val stored = solo.readCurrentPosition(this@MapActivity)
        val own = SecureStore.loadOwnLastPosition(this@MapActivity)
        val current = if (own != null && (stored == null || io.github.vipemee.hopmap.location.OwnPosition.isNewer(stored.toString(), own))) JSONObject(own) else stored
        return JSONArray().also { a -> current?.let { a.put(it) } }
    }

    // --- Personal trace (account private folder): heatmap + timeline ---

    /** Cached sharing state (loaded on IO in onCreate) so the UI thread never reads SecureStore. */
    private var sharingActive = false
    private var traceData: io.github.vipemee.hopmap.trace.TraceData = io.github.vipemee.hopmap.trace.TraceData.EMPTY
    private var seekListenerRegistered = false
    private var highlightMarker: Marker? = null

    // ------------------------------------------------------------------ D5: Car button

    private var carMarker: Marker? = null
    private var carRecord: io.github.vipemee.hopmap.days.ParkingRecord? = null

    private fun setupCar() {
        binding.btnCar.setOnClickListener { showCarCard() }
        binding.llTracePanel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (binding.carCard.visibility == android.view.View.VISIBLE) binding.carCard.post { placeCarCard() }
        }
        binding.btnCarForget.setOnClickListener {
            uiScope.launch(Dispatchers.IO) {
                io.github.vipemee.hopmap.days.ParkingRecorder.forget(this@MapActivity)
                io.github.vipemee.hopmap.sync.DaysUploadRunner.runNowIfDue(this@MapActivity) // the remote parking file goes too (best effort)
                withContext(Dispatchers.Main) { Toast.makeText(this@MapActivity, R.string.car_forgotten, Toast.LENGTH_SHORT).show(); refreshCarButton() }
            }
        }
        // D8: the arrow screen to the car (the reversed walk since the parking, else a straight arrow).
        binding.btnCarWalk.setOnClickListener { startActivity(Intent(this, ReturnActivity::class.java).putExtra(ReturnActivity.EXTRA_CAR, true)) }
        binding.btnCarOpen.setOnClickListener {
            val r = carRecord ?: return@setOnClickListener
            // A plain geo: link to the parking point, opened by the app the owner picks (user-triggered hand-off).
            val uri = android.net.Uri.parse(String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f", r.lat, r.lon, r.lat, r.lon))
            try { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), getString(R.string.car_open_other))) }
            catch (e: Exception) { Toast.makeText(this, e.message ?: "?", Toast.LENGTH_SHORT).show() }
        }
    }

    /** Shows the button only when a parking record exists (read off the main thread). */
    private fun refreshCarButton() {
        uiScope.launch {
            val rec = withContext(Dispatchers.IO) { io.github.vipemee.hopmap.days.ParkingRecorder.latest(this@MapActivity) }
            carRecord = rec
            binding.btnCar.visibility = if (rec != null) android.view.View.VISIBLE else android.view.View.GONE
            if (rec == null) hideCarCard()
        }
    }

    private fun hideCarCard() {
        binding.carCard.visibility = android.view.View.GONE
        carMarker?.let { map?.removeMarker(it) }
        carMarker = null
    }

    /** Tap on Car: centre on the parking position and show ONE line ("Parked at 08:42 - 350 m from you"). */
    private fun showCarCard() {
        val r = carRecord ?: return
        if (binding.carCard.visibility == android.view.View.VISIBLE) { hideCarCard(); return }
        val m = map ?: return
        val ll = LatLng(r.lat, r.lon)
        moveMap(TraceCamera.Move.USER_ASKED, "car", 16.0, CameraUpdateFactory.newLatLngZoom(ll, 16.0), animate = true)
        carMarker?.let { m.removeMarker(it) }
        carMarker = m.addMarker(MarkerOptions().position(ll).title(getString(R.string.parking_button)))
        uiScope.launch {
            val own = withContext(Dispatchers.IO) { SecureStore.loadOwnLastPosition(this@MapActivity)?.let { io.github.vipemee.hopmap.days.FixParser.parse(it) } }
            val time = io.github.vipemee.hopmap.days.DayText.time(r.at, java.time.ZoneId.systemDefault())
            binding.tvCarCard.text = if (own == null) getString(R.string.car_card_nofix, time) else {
                val d = io.github.vipemee.hopmap.days.DayText.distance(Math.round(io.github.vipemee.hopmap.util.Geo.distanceM(own.lat, own.lon, r.lat, r.lon)))
                getString(if (r.manual) R.string.car_card_manual else R.string.car_card, time, d)
            }
            placeCarCard()
            binding.carCard.visibility = android.view.View.VISIBLE
        }
    }

    /** FB3: above the buttons; in My trace above the panel, unless the screen has no room left there (landscape, large font). */
    private fun placeCarCard() {
        val panel = binding.llTracePanel
        val room = if (panel.visibility == android.view.View.VISIBLE) panel.top else 0
        val parent = binding.carCard.parent as android.view.View
        val lp = binding.carCard.layoutParams as android.view.ViewGroup.MarginLayoutParams
        lp.bottomMargin = if (room >= dp(180)) parent.height - room + dp(8) else dp(92)
        binding.carCard.layoutParams = lp
    }

    /** Long press on the map: "Mark parking here?" then the place pressed becomes the parking. */
    private fun askMarkParking(ll: LatLng) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.car_mark_title).setMessage(R.string.car_mark_msg)
            .setPositiveButton(R.string.car_mark_yes) { _, _ ->
                uiScope.launch(Dispatchers.IO) {
                    io.github.vipemee.hopmap.days.ParkingRecorder.markManual(this@MapActivity, ll.latitude, ll.longitude)
                    withContext(Dispatchers.Main) { Toast.makeText(this@MapActivity, R.string.car_marked, Toast.LENGTH_SHORT).show(); refreshCarButton() }
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
    private var highlightPolygon: Polygon? = null // accuracy circle of the highlighted trace point

    /**
     * F8: a refresh never draws the coarse provisional fixes (they stay in the RAW trace). The
     * map keeps the last definitive position and the title bar says "Refreshing...".
     */
    private fun setRefreshing(on: Boolean) {
        runOnUiThread {
            supportActionBar?.subtitle = if (on) getString(R.string.map_refreshing) else null
        }
    }

    /** Removes all live-display point markers/circles/lines (the lists are cleared too). */
    private fun clearPointLayers() {
        val m = map ?: return
        for (marker in markers) m.removeMarker(marker)
        for (polygon in polygons) m.removePolygon(polygon)
        for (line in lines) m.removePolyline(line)
        members.clear()
        markers.clear()
        ownMarker = null
        polygons.clear()
        lines.clear()
        clearHeatmapLayers()
    }

    /** Toggles between the "live positions" view and the "my trace" view (heatmap + timeline). */
    /** "Live position" button: back to live mode, refresh the data and focus on the current position. */
    private fun showLive() {
        hopAnimator?.cancel(); hopAnimator = null
        traceGeom = null; curPad = -1; popupOpen = false; traceSig = null
        rangeFromMs = 0L
        rangeToMs = 0L
        placeBox = null
        camera.openLive()
        binding.llTracePanel.visibility = android.view.View.GONE
        highlightMarker?.let { map?.removeMarker(it) }
        highlightPolygon?.let { map?.removePolygon(it) }
        highlightMarker = null
        highlightPolygon = null
        neighbourMarker?.let { map?.removeMarker(it) }
        neighbourMarker = null
        updateFabUi()
        refreshPositions() // updates the data AND focuses on the current position
    }

    /** "My trace" button: switch to trace mode and (re)load the trace. */
    private fun showTrace() {
        bubble?.close()
        pendingTrace = false
        hopAnimator?.cancel(); hopAnimator = null
        traceSig = null; traceGeom = null; curPad = -1
        camera.openTrace() // UI-A3b-11: a new opening shows the whole trace once
        binding.tvEmpty.visibility = android.view.View.GONE
        LogFile.log(TAG, "camera: trace asked (${if (rangeFromMs > 0L) "period of ${(rangeToMs - rangeFromMs) / 60_000L} min" else "all"}${if (placeBox != null) ", a place" else ""})")
        updateFabUi()
        // Show the locally cached trace immediately — local storage is always the primary
        // store (works without any Murena account); then refresh from the network if any.
        // All of it off the main thread: decrypting + parsing the 30-day trace is heavy.
        uiScope.launch(Dispatchers.IO) {
            val bench = io.github.vipemee.hopmap.trace.TraceBench.useBench // F4-1: debug builds only
            val tOpen = System.currentTimeMillis()
            // F4-1: the rows as stored JSON text (no org.json parse of the whole trace).
            // D9: the waiting indicator appears only when the local load lasts longer than the progress setting.
            val cached = TaskProgress(this@MapActivity, uiScope).during(R.string.progress_trace) { io.github.vipemee.hopmap.trace.TraceData(
                if (rangeFromMs > 0L) SecureStore.daysStore(this@MapActivity).loadTraceRowsBetween(io.github.vipemee.hopmap.store.TraceStore.KIND_FILTERED, rangeFromMs, rangeToMs) // D3: only the part asked for
                else if (bench) io.github.vipemee.hopmap.store.TraceStore.bench(this@MapActivity).loadTraceRows(io.github.vipemee.hopmap.store.TraceStore.KIND_FILTERED)
                else SecureStore.loadOwnTraceRows(this@MapActivity),
            ) }
            val tLoaded = System.currentTimeMillis()
            if (cached.size > 0 || rangeFromMs > 0L) redrawTrace(cached, tOpen, tLoaded)
            if (bench) return@launch // synthetic data: never merged with or uploaded to the account
            if (rangeFromMs > 0L) return@launch // D3: one part of the local trace, no refresh from the account
            val account = SecureStore.loadAccount(this@MapActivity) ?: return@launch // local-only: cache already shown
            try {
                val base = dav.findAccountBase(
                    account.server,
                    io.github.vipemee.hopmap.webdav.DavCredentials.Account(account.login, account.appPassword),
                )
                val solo = SoloSync.prepare(this@MapActivity, dav, account, base, SecureStore.getOrCreateMemberId(this@MapActivity))
                // Single account trace (private HopMap/solo/ folder + systematic local cache):
                // identical in solo mode and in group mode (revised ADR 15).
                val trace = solo.readTrace(this@MapActivity, SecureStore.loadUserRetentionDays(this@MapActivity))
                // redrawTrace skips the render if the user switched back to live meanwhile.
                redrawTrace(io.github.vipemee.hopmap.trace.TraceData.of(trace))
                withContext(Dispatchers.Main) {
                    if (!traceMode) return@withContext
                    Toast.makeText(this@MapActivity, resources.getQuantityString(R.plurals.trace_points, trace.length(), trace.length()), Toast.LENGTH_SHORT).show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // F3: leaving the trace or closing the screen cancels this job: not an error, no message
            } catch (e: Exception) {
                LogFile.log(TAG, "trace refresh failed: ${LogFile.brief(e)}")
                withContext(Dispatchers.Main) {
                    // Stay in trace mode (the trace of this phone is displayed); one plain sentence, no technical text.
                    Toast.makeText(this@MapActivity, R.string.trace_refresh_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Highlights the FAB of the current mode (live vs trace): dark bg + white icon when active. */
    private fun updateFabUi() {
        val activeBg = ContextCompat.getColor(this, R.color.ic_launcher_background)
        val inactiveBg = android.graphics.Color.WHITE
        val white = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
        val dark = android.content.res.ColorStateList.valueOf(activeBg)
        binding.fabTrace.visibility = if (traceMode) android.view.View.VISIBLE else android.view.View.GONE // OF-C5
        binding.fabPhones.visibility = if (traceMode) android.view.View.GONE else android.view.View.VISIBLE // the phones are not drawn over a trace
        binding.fabFocus.backgroundTintList = android.content.res.ColorStateList.valueOf(if (traceMode) inactiveBg else activeBg)
        binding.fabFocus.imageTintList = if (traceMode) dark else white
        binding.fabTrace.backgroundTintList = android.content.res.ColorStateList.valueOf(if (traceMode) activeBg else inactiveBg)
        binding.fabTrace.imageTintList = if (traceMode) white else dark
    }

    /**
     * Online trace + heatmap: time-ordered positions are linked by segments;
     * static positions are filtered out (we only keep the first and last point
     * of each cluster of adjacent points within the accuracy circle, so as not to
     * skew the heatmap at stops). Each segment is colored by the density
     * of overlapping segments (~500 m cells), normalized by the max, on a
     * viridis scale (colorblind-safe).
     */
    /**
     * Loads + parses + geometry on background dispatchers, then renders on main: the trace
     * poll, the refresh and the trace button all go through here (decrypting/parsing a 30-day
     * trace and building thousands of segments on the UI thread caused ANRs).
     */
    private suspend fun redrawTrace(points: io.github.vipemee.hopmap.trace.TraceData? = null, tOpen: Long = 0L, tLoaded: Long = 0L) {
        val all = points ?: withContext(Dispatchers.IO) { io.github.vipemee.hopmap.trace.TraceData(SecureStore.loadOwnTraceRows(this@MapActivity)) }
        // UI-A3b-11: the poll redraws only when the stored trace changed (same rows = nothing to do, the selection stays).
        val sig = "${all.size}:${all.rows.lastOrNull()?.hashCode()}:$rangeFromMs:$rangeToMs"
        if (points == null && sig == traceSig) return
        traceSig = sig
        val from = rangeFromMs
        val to = rangeToMs
        val pts = if (from <= 0L) all else all.between(from, to) { r -> io.github.vipemee.hopmap.trace.TraceFields.timestamp(r)?.let { io.github.vipemee.hopmap.days.FixParser.parseTime(it) } } // EX2: keeps the whole-trace numbers
        val minWidthM = withContext(Dispatchers.IO) { SecureStore.loadTraceMinWidthM(this@MapActivity) }
        val tGeo0 = System.currentTimeMillis()
        // OF-A7: every point shows the activity of the trip it belongs to (the refined or corrected one), not its own first reading.
        val acts = withContext(Dispatchers.IO) {
            try { io.github.vipemee.hopmap.trace.TraceActivities.of(DaysRepository.loadSummaries(SecureStore.daysStore(this@MapActivity), DaysRepository.mergeTolMs(this@MapActivity))) }
            catch (e: Exception) { io.github.vipemee.hopmap.trace.TraceActivities.NONE }
        }
        val geom = withContext(Dispatchers.Default) { computeHeatmap(pts, minWidthM, acts) }
        val tGeo1 = System.currentTimeMillis()
        withContext(Dispatchers.Main) {
            if (!traceMode) return@withContext
            placeBox?.let { b -> // a place is never shown narrower than the minimum width of a trace
                b[2] = minWidthM / 111_320.0 / 2
                b[3] = b[2] / Math.cos(Math.toRadians(b[0])).coerceAtLeast(0.01)
            }
            traceData = pts
            traceActs = acts
            val tR0 = System.currentTimeMillis()
            // UI-A3b-11: keep the pad the user is on (by time), and the camera, across redraws; only the first draw frames.
            val oldPads = traceGeom?.pads
            val keepT = oldPads?.getOrNull(curPad)?.t0
            val keepNewest = oldPads != null && curPad == oldPads.size - 1
            renderHeatmap(geom)
            val keepPad = if (geom == null) -1 else io.github.vipemee.hopmap.trace.TraceHop.keepSelection(
                keepT, keepNewest, LongArray(geom.pads.size) { geom.pads[it].t0 }, LongArray(geom.pads.size) { geom.pads[it].t1 })
            setupTraceTimeline(pts, geom?.padRow?.getOrNull(keepPad) ?: -1)
            requestTraceFit()
            val tR1 = System.currentTimeMillis()
            // F4-1: where the time goes (counts and milliseconds only).
            if (tOpen > 0L) {
                LogFile.log(TAG, "trace screen: points=${pts.size} line=${geom?.lineCount} segments=${geom?.segmentCount} load=${tLoaded - tOpen} ms geometry=${tGeo1 - tGeo0} ms render(main)=${tR1 - tR0} ms total=${tR1 - tOpen} ms")
                // Time until the map has drawn the new sources (first idle after the render).
                val idle = object : org.maplibre.android.maps.MapView.OnDidBecomeIdleListener {
                    override fun onDidBecomeIdle() {
                        mapView.removeOnDidBecomeIdleListener(this)
                        LogFile.log(TAG, "trace screen: map idle after ${System.currentTimeMillis() - tOpen} ms from the tap")
                    }
                }
                mapView.addOnDidBecomeIdleListener(idle)
            }
        }
    }

    private fun renderHeatmap(geom: io.github.vipemee.hopmap.trace.TraceGeometry.Result?) {
        val m = map ?: return
        clearPointLayers()
        highlightMarker?.let { m.removeMarker(it) }
        highlightPolygon?.let { m.removePolygon(it) }
        highlightMarker = null
        highlightPolygon = null
        neighbourMarker?.let { map?.removeMarker(it) }
        neighbourMarker = null
        traceGeom = geom
        curPad = -1
        if (geom == null) return
        val style = m.style ?: return
        // UI-A3b: the viewer's pond (hopmap-viewer trace-render.mjs): grey long dash across a data hole, dashed hop arcs coloured
        // by activity, a lily pad per point fading with age, ONE bigger pad per stay; the animal sits on the selected pad.
        // One GeoJSON source per kind and data-driven styles: a handful of map objects whatever the trace length (F4).
        fun src(id: String) = style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(id)
            ?: org.maplibre.android.style.sources.GeoJsonSource(id).also { style.addSource(it) }
        val gapsSrc = src(SRC_TRACE_GAPS)
        val arcsSrc = src(SRC_TRACE_ARCS)
        val padsSrc = src(SRC_TRACE_PADS)
        val animal = Math.floorMod(SecureStore.loadOwnStyle(this), io.github.vipemee.hopmap.trace.TracePond.PAD_FILL.size)
        val padFill = io.github.vipemee.hopmap.trace.TracePond.PAD_FILL[animal]
        val padStroke = io.github.vipemee.hopmap.trace.TracePond.PAD_STROKE[animal]
        if (style.getLayer(LYR_TRACE_GAPS) == null) {
            addBelowAnnotations(style, 
                org.maplibre.android.style.layers.LineLayer(LYR_TRACE_GAPS, SRC_TRACE_GAPS).withProperties(
                    org.maplibre.android.style.layers.PropertyFactory.lineColor("#6B7280"),
                    org.maplibre.android.style.layers.PropertyFactory.lineOpacity(0.6f),
                    org.maplibre.android.style.layers.PropertyFactory.lineWidth(2f),
                    org.maplibre.android.style.layers.PropertyFactory.lineDasharray(arrayOf(5f, 4f)), // viewer '10 8' px at width 2
                )
            )
        }
        if (style.getLayer(LYR_TRACE_ARCS) == null) {
            addBelowAnnotations(style, 
                org.maplibre.android.style.layers.LineLayer(LYR_TRACE_ARCS, SRC_TRACE_ARCS).withProperties(
                    org.maplibre.android.style.layers.PropertyFactory.lineColor(
                        org.maplibre.android.style.expressions.Expression.toColor(org.maplibre.android.style.expressions.Expression.get("c"))),
                    org.maplibre.android.style.layers.PropertyFactory.lineOpacity(org.maplibre.android.style.expressions.Expression.get("o")),
                    org.maplibre.android.style.layers.PropertyFactory.lineWidth(3f),
                    org.maplibre.android.style.layers.PropertyFactory.lineCap(org.maplibre.android.style.layers.Property.LINE_CAP_ROUND),
                    org.maplibre.android.style.layers.PropertyFactory.lineDasharray(arrayOf(0.67f, 2.33f)), // viewer '2 7' px at width 3
                )
            )
        }
        val zoomRadius = { lo: Float, mid: Float, hi: Float ->
            org.maplibre.android.style.expressions.Expression.interpolate(
                org.maplibre.android.style.expressions.Expression.linear(), org.maplibre.android.style.expressions.Expression.zoom(),
                org.maplibre.android.style.expressions.Expression.stop(10, lo),
                org.maplibre.android.style.expressions.Expression.stop(14, mid),
                org.maplibre.android.style.expressions.Expression.stop(17, hi),
            )
        }
        val fadeOf = { base: Float, span: Float ->
            org.maplibre.android.style.expressions.Expression.sum(
                org.maplibre.android.style.expressions.Expression.literal(base),
                org.maplibre.android.style.expressions.Expression.product(
                    org.maplibre.android.style.expressions.Expression.literal(span),
                    org.maplibre.android.style.expressions.Expression.get("o")),
            )
        }
        style.getLayer(LYR_TRACE_PADS)?.let { style.removeLayer(it) } // the animal (My icon) may have changed: new pad colours
        style.getLayer(LYR_TRACE_STAY_PADS)?.let { style.removeLayer(it) }
        addBelowAnnotations(style, 
            org.maplibre.android.style.layers.CircleLayer(LYR_TRACE_PADS, SRC_TRACE_PADS).withProperties(
                org.maplibre.android.style.layers.PropertyFactory.circleRadius(zoomRadius(2.5f, 5f, 7f)),
                org.maplibre.android.style.layers.PropertyFactory.circleColor(padFill),
                org.maplibre.android.style.layers.PropertyFactory.circleOpacity(fadeOf(0.35f, 0.65f)),
                org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor(padStroke),
                org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth(1f),
                org.maplibre.android.style.layers.PropertyFactory.circleStrokeOpacity(fadeOf(0.4f, 0.6f)),
            ).withFilter(org.maplibre.android.style.expressions.Expression.eq(
                org.maplibre.android.style.expressions.Expression.get("s"), org.maplibre.android.style.expressions.Expression.literal(0)))
        )
        addBelowAnnotations(style, 
            org.maplibre.android.style.layers.CircleLayer(LYR_TRACE_STAY_PADS, SRC_TRACE_PADS).withProperties(
                org.maplibre.android.style.layers.PropertyFactory.circleRadius(zoomRadius(6f, 10f, 12f)),
                org.maplibre.android.style.layers.PropertyFactory.circleColor(padFill),
                org.maplibre.android.style.layers.PropertyFactory.circleOpacity(0.9f),
                org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor(padStroke),
                org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth(3f),
            ).withFilter(org.maplibre.android.style.expressions.Expression.eq(
                org.maplibre.android.style.expressions.Expression.get("s"), org.maplibre.android.style.expressions.Expression.literal(1)))
        )
        gapsSrc.setGeoJson(geom.gapsJson)
        arcsSrc.setGeoJson(geom.arcsJson)
        padsSrc.setGeoJson(geom.padsJson)
    }

    /** OF-C3: the place asked for from a day (centre lat, lon, half height, half width), shown when the period holds no point of its own. */
    private var placeBox: DoubleArray? = null

    /**
     * OF-C3: the ONE way to move the camera. [camera] decides; in trace mode every request is logged (reason and zoom, never a
     * position), so an exported backup tells what moved the map.
     */
    private fun moveMap(
        move: TraceCamera.Move, reason: String, zoom: Double, to: org.maplibre.android.camera.CameraUpdate, animate: Boolean = false,
        then: MapLibreMap.CancelableCallback? = null,
    ): Boolean {
        val m = map ?: return false
        val ok = camera.allows(move)
        if (camera.inTrace) LogFile.log(TAG, "camera: $reason ${if (ok) "moves" else "refused"} zoom=${String.format(Locale.US, "%.1f", zoom)}")
        if (!ok) return false
        if (animate) m.animateCamera(to, then) else m.moveCamera(to)
        return true
    }

    /** OF-C3: shows the whole trace of this opening, once, when the panel that covers a part of the map has its real place. */
    private fun requestTraceFit() {
        if (!camera.inTrace || !camera.fitPending) return
        binding.root.doOnPreDraw { fitTrace() }
        binding.root.invalidate()
    }

    private fun fitTrace() {
        val m = map ?: return
        if (!camera.inTrace || !camera.fitPending) return
        val g = traceGeom
        val box = if (g != null) doubleArrayOf(g.cLat, g.cLon, g.latHalf, g.lonHalf) else placeBox ?: return
        val d = mapView.pixelRatio.toDouble()
        val top = traceFreeTop(); val bottom = traceFreeBottom()
        val c = TraceFit.camera(box[0], box[1], box[2], box[3], mapView.width / d, mapView.height / d, top / d, bottom / d, 24.0)
        if (c == null) {
            LogFile.log(TAG, "camera: fit waits, the map has no size yet")
            mapView.doOnNextLayout { requestTraceFit() }
            return
        }
        val to = CameraUpdateFactory.newCameraPosition(org.maplibre.android.camera.CameraPosition.Builder()
            .target(LatLng(c.lat, c.lon)).zoom(c.zoom).bearing(0.0).tilt(0.0).padding(0.0, 0.0, 0.0, 0.0).build())
        val what = when { g == null -> "place without points"; rangeFromMs > 0L -> "period"; else -> "all" }
        if (!moveMap(TraceCamera.Move.FIT_TRACE, "fit $what (points=${traceData.size}, map ${mapView.width}x${mapView.height}, free ${top.toInt()}-${bottom.toInt()})", c.zoom, to)) return
        camera.fitted()
        // Only a line in the log: what the camera really shows once the map is at rest. Nothing is moved again.
        mapView.addOnDidBecomeIdleListener(object : org.maplibre.android.maps.MapView.OnDidBecomeIdleListener {
            override fun onDidBecomeIdle() {
                mapView.removeOnDidBecomeIdleListener(this)
                if (!camera.inTrace) return
                val nw = m.projection.toScreenLocation(LatLng(box[0] + box[2], box[1] - box[3]))
                val se = m.projection.toScreenLocation(LatLng(box[0] - box[2], box[1] + box[3]))
                val inside = nw.x >= 0f && se.x <= mapView.width && nw.y >= top - 2f && se.y <= bottom + 2f
                LogFile.log(TAG, "camera: at rest zoom=${String.format(Locale.US, "%.1f", m.cameraPosition.zoom)}, whole trace in the free part: $inside")
            }
        })
    }

    /** The y (map pixels) below the signs and messages at the top of the map. */
    private fun traceFreeTop(): Float {
        val b = IntArray(2); mapView.getLocationOnScreen(b)
        var y = 48f * resources.displayMetrics.density
        for (v in listOf<android.view.View>(binding.llStatusIcons, binding.tvStatusLine, binding.tvRecordingOff)) if (v.isShown && v.height > 0) {
            val a = IntArray(2); v.getLocationOnScreen(a)
            y = maxOf(y, (a[1] - b[1] + v.height).toFloat())
        }
        return y.coerceAtMost(mapView.height * 0.4f)
    }

    /** UI-A3b: the trace layers go under the marker annotations (the animal, popups), whatever the order they are added in. */
    private fun addBelowAnnotations(style: org.maplibre.android.maps.Style, layer: org.maplibre.android.style.layers.Layer) {
        val ann = style.layers.firstOrNull { it.id.contains("annotations") }?.id
        if (ann != null) style.addLayerBelow(layer, ann) else style.addLayer(layer)
    }

    /** Empties the trace heatmap sources (live mode / any full redraw). */
    private fun clearHeatmapLayers() {
        val style = map?.style ?: return
        val empty = """{"type":"FeatureCollection","features":[]}"""
        style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(SRC_TRACE_HEAT)?.setGeoJson(empty)
        style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(SRC_TRACE_LINK)?.setGeoJson(empty)
        style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(SRC_TRACE_DETAIL)?.setGeoJson(empty)
        style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(SRC_TRACE_GAPS)?.setGeoJson(empty)
        style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(SRC_TRACE_STAYS)?.setGeoJson(empty)
        style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(SRC_TRACE_ARCS)?.setGeoJson(empty)
        style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(SRC_TRACE_PADS)?.setGeoJson(empty)
    }

    /** Pure geometry (no map, no UI, F4-2): safe on Dispatchers.Default. Null when there is nothing to draw. */
    private fun computeHeatmap(points: io.github.vipemee.hopmap.trace.TraceData, minWidthM: Float, acts: io.github.vipemee.hopmap.trace.TraceActivities): io.github.vipemee.hopmap.trace.TraceGeometry.Result? =
        io.github.vipemee.hopmap.trace.TraceGeometry.compute(
            points,
            io.github.vipemee.hopmap.trace.TraceGeometry.Params(
                toleranceM = SecureStore.loadTraceSimplifyM(this).toDouble(),
                maxPoints = SecureStore.loadTraceMaxPoints(this),
                detailMaxPoints = SecureStore.loadTraceDetailMaxPoints(this),
                minWidthM = minWidthM.toDouble(),
                design = SecureStore.loadTraceDesign(this),
                arcVertexBudget = io.github.vipemee.hopmap.auth.MvSettings.get(this, io.github.vipemee.hopmap.auth.MvSettings.TRACE_ARC_VERTICES).toInt(),
                activityAt = acts::at,
            ),
        )


    // ------------------------------------------------------------------ UI-A3 / UI-A3b: the animal hops from pad to pad in My trace

    /** UI-A3b: the pond of the shown trace (pads and their rows), and the pad the animal sits on (-1 = none yet). */
    private var traceGeom: io.github.vipemee.hopmap.trace.TraceGeometry.Result? = null
    private var curPad = -1
    private var hopAnimator: android.animation.ValueAnimator? = null
    private var traceActs = io.github.vipemee.hopmap.trace.TraceActivities.NONE
    /** UI-A3b: a marker popup is open; the next map tap only closes it (MapLibre closes it before it reports the tap). */
    private var popupOpen = false
    /** UI-A3b-11: the stored trace last drawn (size, last row, period): the poll redraws only when it changed. */
    private var traceSig: String? = null

    /** Moves the animal [dir] pads in time: -1 previous, +1 next (a stay is ONE pad, a gap is hopped across). The buttons, the side taps and TalkBack all call this. */
    private fun hopTrace(dir: Int) {
        if (!traceMode || traceData.size == 0) return
        val g = traceGeom ?: return
        val n = g.pads.size
        if (n == 0) return
        val nk = io.github.vipemee.hopmap.trace.TraceHop.hop(curPad, dir, n)
        if (nk == curPad) {
            Toast.makeText(this, getString(if (dir < 0) R.string.trace_hop_first else R.string.trace_hop_last), Toast.LENGTH_SHORT).show()
            return
        }
        hopToPad(nk)
    }

    /** The animal hops (animated along the arc) to pad [k]; the timeline, the info line and the accuracy circle follow; the camera follows when the pad is off-screen. */
    private fun hopToPad(k: Int) {
        val g = traceGeom ?: return
        val pad = g.pads.getOrNull(k) ?: return
        val row = g.padRow.getOrNull(k)?.takeIf { it >= 0 } ?: return
        val from = g.pads.getOrNull(curPad)
        binding.seekTrace.progress = row
        highlightTracePoint(row, animateFrom = from, padIndex = k)
        followPadIfHidden(k) // UI-A3b-9A: also when the pad is behind the panel
    }

    /**
     * UI-A3b-9A: pans the map when pad [k] is off-screen OR hidden behind the info panel or the buttons, so that the animal
     * shows in the free part above the panel. Used by hops, pad taps, the slider and Find a moment.
     */
    private fun followPadIfHidden(k: Int) {
        val m = map ?: return
        val pad = traceGeom?.pads?.getOrNull(k) ?: return
        val target = LatLng(pad.lat, pad.lon)
        val d = resources.displayMetrics.density
        val w = mapView.width.toFloat(); val h = mapView.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val freeBottom = traceFreeBottom()
        val freeTop = 56f * d // the status icons at the top of the map
        val sp = m.projection.toScreenLocation(target)
        if (io.github.vipemee.hopmap.trace.TraceHop.padSeen(sp.x, sp.y, w, freeTop, freeBottom, 40f * d, 48f * d)) return
        // UI-A3b-11: the new centre comes from the map scale only (not from the current, maybe still moving, camera), and the
        // camera keeps no padding, so the animal lands in the middle of the free part above the panel, never at an edge.
        // getMetersPerPixelAtLatitude counts density-independent pixels: divide by the density for screen pixels.
        val c = io.github.vipemee.hopmap.trace.TraceHop.centreForPad(pad.lat, pad.lon, h, freeTop, freeBottom, m.projection.getMetersPerPixelAtLatitude(pad.lat) / d)
        moveMap(TraceCamera.Move.USER_ASKED, "hop or slider to a hidden pad", m.cameraPosition.zoom, CameraUpdateFactory.newCameraPosition(
            org.maplibre.android.camera.CameraPosition.Builder().target(LatLng(c[0], c[1])).zoom(m.cameraPosition.zoom).padding(0.0, 0.0, 0.0, 0.0).build()), animate = true)
    }

    /** UI-A3b-9A: the y (in map pixels) where the trace panel begins (the panel and the buttons below it hide the map). */
    private fun traceFreeBottom(): Float {
        val h = mapView.height.toFloat()
        val panel = binding.llTracePanel
        if (panel.visibility != android.view.View.VISIBLE || panel.height == 0) return h * 0.62f // not laid out yet: about where it lands
        val a = IntArray(2); val b = IntArray(2)
        panel.getLocationOnScreen(a); mapView.getLocationOnScreen(b)
        return (a[1] - b[1]).toFloat().coerceIn(h * 0.3f, h)
    }
    /** UI-A3b: puts the animal (My icon) on [to]; with [from], a short hop along the viewer's arc (a straight jump across a gap). */
    private fun moveFrog(to: io.github.vipemee.hopmap.trace.TracePond.Pad, from: io.github.vipemee.hopmap.trace.TracePond.Pad?, title: String, snippet: String) {
        val m = map ?: return
        hopAnimator?.cancel()
        hopAnimator = null
        val dest = LatLng(to.lat, to.lon)
        val frog = highlightMarker ?: m.addMarker(
            MarkerOptions().position(if (from != null) LatLng(from.lat, from.lon) else dest).title(title).snippet(snippet)
                .icon(org.maplibre.android.annotations.IconFactory.getInstance(this)
                    .fromBitmap(AnimalStyles.bitmap(SecureStore.loadOwnStyle(this), resources.displayMetrics.density * 1.4f)))
        ).also { highlightMarker = it }
        frog.title = title
        frog.snippet = snippet
        val ms = io.github.vipemee.hopmap.auth.MvSettings.get(this, io.github.vipemee.hopmap.auth.MvSettings.TRACE_HOP_MS).toLong()
        if (from == null || ms <= 0L || (from.lat == to.lat && from.lon == to.lon)) { frog.position = dest; m.updateMarker(frog); return }
        val straight = to.gapBefore && to.first > from.last || from.gapBefore && from.first > to.last
        hopAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { a ->
                val t = (a.animatedValue as Float).toDouble()
                val q = if (straight) doubleArrayOf(from.lat + (to.lat - from.lat) * t, from.lon + (to.lon - from.lon) * t)
                else io.github.vipemee.hopmap.trace.TracePond.arcPoint(from.lat, from.lon, to.lat, to.lon, t)
                frog.position = LatLng(q[0], q[1])
                m.updateMarker(frog)
            }
            start()
        }
    }

    // ------------------------------------------------------------------ U8: find a moment in My trace

    /** The position points of the displayed trace in time order: index into the rows, time, and the end of the still period each stands for. */
    private class MomentIndex(val source: io.github.vipemee.hopmap.trace.TraceData, val rowIdx: IntArray, val times: LongArray, val stayUntil: LongArray)

    private var momentIndex: MomentIndex? = null
    private var neighbourMarker: Marker? = null

    private suspend fun momentIndexFor(td: io.github.vipemee.hopmap.trace.TraceData): MomentIndex {
        momentIndex?.takeIf { it.source === td }?.let { return it }
        val built = withContext(Dispatchers.Default) {
            class Pt(val row: Int, val t: Long, val until: Long)
            val pts = ArrayList<Pt>(td.rows.size)
            for ((i, r) in td.rows.withIndex()) {
                if (io.github.vipemee.hopmap.trace.TraceFields.position(r) == null) continue // an event, not a point
                val t = io.github.vipemee.hopmap.trace.TraceFields.timestamp(r)?.let { io.github.vipemee.hopmap.days.FixParser.parseTime(it) } ?: continue
                val u = io.github.vipemee.hopmap.trace.TraceFields.replacedTimestamp(r)?.let { io.github.vipemee.hopmap.days.FixParser.parseTime(it) } ?: t
                pts.add(Pt(i, t, Math.max(t, u)))
            }
            pts.sortBy { it.t } // stable: equal times keep the order they are drawn in
            MomentIndex(td, IntArray(pts.size) { pts[it].row }, LongArray(pts.size) { pts[it].t }, LongArray(pts.size) { pts[it].until })
        }
        momentIndex = built
        return built
    }

    /** The "Find a moment" action: date picker, then time picker, both limited to the period shown. */
    private fun findMoment() {
        if (!traceMode) return
        uiScope.launch {
            val idx = momentIndexFor(traceData)
            if (idx.times.isEmpty()) { Toast.makeText(this@MapActivity, R.string.find_moment_empty, Toast.LENGTH_LONG).show(); return@launch }
            val b = io.github.vipemee.hopmap.trace.MomentFinder.Bounds(idx.times.first(), Math.max(idx.times.last(), idx.stayUntil.max()), java.time.ZoneId.systemDefault()) // a still period reaches to its replaced time
            val constraints = com.google.android.material.datepicker.CalendarConstraints.Builder()
                .setStart(b.firstUtcDayMs).setEnd(b.lastUtcDayMs).setOpenAt(b.lastUtcDayMs)
                .setValidator(com.google.android.material.datepicker.CompositeDateValidator.allOf(listOf(
                    com.google.android.material.datepicker.DateValidatorPointForward.from(b.firstUtcDayMs),
                    com.google.android.material.datepicker.DateValidatorPointBackward.before(b.lastUtcDayMs + 1),
                ))).build()
            val picker = com.google.android.material.datepicker.MaterialDatePicker.Builder.datePicker()
                .setTitleText(R.string.find_moment_pick_date).setSelection(b.lastUtcDayMs).setCalendarConstraints(constraints).build()
            picker.addOnPositiveButtonClickListener { sel -> pickMomentTime(b, idx, b.dateOfPicker(sel)) }
            picker.show(supportFragmentManager, "find_moment_date")
        }
    }

    private fun pickMomentTime(b: io.github.vipemee.hopmap.trace.MomentFinder.Bounds, idx: MomentIndex, date: java.time.LocalDate) {
        val proposal = when (date) { b.lastDate -> b.latestTime(date); b.firstDate -> b.earliestTime(date); else -> java.time.LocalTime.NOON }
        val is24 = android.text.format.DateFormat.is24HourFormat(this)
        val tp = com.google.android.material.timepicker.MaterialTimePicker.Builder()
            .setTimeFormat(if (is24) com.google.android.material.timepicker.TimeFormat.CLOCK_24H else com.google.android.material.timepicker.TimeFormat.CLOCK_12H)
            .setHour(proposal.hour).setMinute(proposal.minute).setTitleText(R.string.find_moment_pick_time).build()
        tp.addOnPositiveButtonClickListener {
            val ms = b.instant(date, java.time.LocalTime.of(tp.hour, tp.minute))
            if (!b.containsMinute(ms)) {
                // Refused with a plain message, and the picker comes back.
                val from = b.earliestTime(date).withSecond(0).withNano(0); val to = b.latestTime(date).withSecond(0).withNano(0)
                Toast.makeText(this, getString(R.string.find_moment_outside, from.toString(), to.toString()), Toast.LENGTH_LONG).show()
                pickMomentTime(b, idx, date)
            } else showMoment(idx, ms, date, b.zone)
        }
        tp.show(supportFragmentManager, "find_moment_time")
    }

    /** Centres on the closest recorded point, opens its popup and says how far it is from what was asked; in a gap shows both sides. */
    private fun showMoment(idx: MomentIndex, requestedMs: Long, date: java.time.LocalDate, zone: java.time.ZoneId) {
        val m = map ?: return
        uiScope.launch {
            val gapMs = withContext(Dispatchers.IO) { SecureStore.loadTraceStayMinMs(this@MapActivity) }
            val r = io.github.vipemee.hopmap.trace.MomentFinder.find(idx.times, requestedMs, gapMs,
                flaggedGapBefore = { k -> traceData.rows[idx.rowIdx[k]].contains("\"gap_reason\":\"") },
                stayUntil = { k -> idx.stayUntil[k] }) ?: return@launch
            val row = idx.rowIdx[r.index]
            binding.seekTrace.progress = row
            highlightTracePoint(row)
            val ll = traceData.feature(row)?.optJSONObject("geometry")?.optJSONArray("coordinates")?.let { LatLng(it.getDouble(1), it.getDouble(0)) }
            val z = Math.max(m.cameraPosition.zoom, 15.0)
            if (ll != null) moveMap(TraceCamera.Move.USER_ASKED, "find a moment", z, CameraUpdateFactory.newLatLngZoom(ll, z), animate = true)
            highlightMarker?.let { m.selectMarker(it) }
            fun clock(ms: Long) = io.github.vipemee.hopmap.days.DayText.time(ms, zone)
            fun dayOf(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            val lines = ArrayList<String>()
            // In a still period the point stands for the whole span: the stay line says it, a distance in time would mislead.
            if (!r.inStay) lines += when {
                r.exact -> getString(R.string.find_moment_exact)
                r.offsetMs < 0 -> getString(R.string.find_moment_before, io.github.vipemee.hopmap.days.DayText.duration(-r.offsetMs / 1000))
                else -> getString(R.string.find_moment_after, io.github.vipemee.hopmap.days.DayText.duration(r.offsetMs / 1000))
            }
            if (r.inStay) lines += getString(R.string.find_moment_still, clock(idx.times[r.index]), clock(idx.stayUntil[r.index]))
            if (r.inGap && r.before != null && r.after != null) {
                lines += getString(R.string.find_moment_gap, clock(idx.times[r.before]), clock(idx.times[r.after]))
                // The other neighbour is drawn too, so both sides of the silence can be seen.
                val other = if (r.index == r.before) r.after else r.before
                traceData.feature(idx.rowIdx[other])?.optJSONObject("geometry")?.optJSONArray("coordinates")?.let { c ->
                    neighbourMarker = m.addMarker(MarkerOptions().position(LatLng(c.getDouble(1), c.getDouble(0)))
                        .title(getString(R.string.find_moment_other_side, clock(idx.times[other]))))
                }
            }
            val firstOnDay = r.before?.let { dayOf(idx.times[it]) == date } == true || r.after?.let { dayOf(idx.times[it]) == date } == true
            if (!firstOnDay && !r.inStay) lines += getString(R.string.find_moment_no_day)
            binding.tvTraceTime.append("\n" + lines.joinToString("\n"))
        }
    }

    /** Timeline: a SeekBar sweeps the trace; the nearest position is highlighted. */
    private fun setupTraceTimeline(points: io.github.vipemee.hopmap.trace.TraceData, selectRow: Int = -1) {
        // The timeline belongs to trace mode only — never leave it visible in live mode.
        if (!traceMode) {
            binding.llTracePanel.visibility = android.view.View.GONE
            return
        }
        if (points.size == 0) {
            // U8-4: an empty period keeps the panel, with the action disabled and the reason.
            binding.llTracePanel.visibility = android.view.View.VISIBLE
            binding.seekTrace.visibility = android.view.View.GONE
            binding.btnFindMoment.isEnabled = false
            binding.tvTraceTime.text = getString(R.string.find_moment_empty)
            return
        }
        binding.seekTrace.visibility = android.view.View.VISIBLE
        binding.btnFindMoment.isEnabled = true
        binding.llTracePanel.visibility = android.view.View.VISIBLE
        binding.seekTrace.max = points.size - 1
        if (!seekListenerRegistered) {
            seekListenerRegistered = true
            binding.seekTrace.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser && progress != seekBar?.progress) return
                    highlightTracePoint(progress)
                    if (fromUser) followPadIfHidden(curPad) // UI-A3b-3A: the slider reaches the whole period, the map follows
                }
                override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
            })
        }
        val row = if (selectRow in 0 until points.size) selectRow else points.size - 1 // UI-A3b-11: the kept selection
        binding.seekTrace.progress = row
        highlightTracePoint(row)
    }

    /**
     * Highlights the trace point at the given index: marker with the datetime (the replaced
     * fix's time when the point was kept) + accuracy value, and its accuracy circle — same
     * information as a live-mode point.
     */
    private fun highlightTracePoint(index: Int, animateFrom: io.github.vipemee.hopmap.trace.TracePond.Pad? = null, padIndex: Int = -1) {
        if (index < 0 || index >= traceData.size) return
        val m = map ?: return
        val f = traceData.feature(index) ?: return
        if (f.isNull("geometry")) return // trace event, not a position
        val c = f.getJSONObject("geometry").getJSONArray("coordinates")
        val ll = LatLng(c.getDouble(1), c.getDouble(0))
        val p = f.optJSONObject("properties")
        val icon = (io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(f.toString()).takeIf { it > 0L }?.let { traceActs.at(it) })?.let { activityIcon(it) } ?: motionIcon(p)
        val ts = formatLocalTs(io.github.vipemee.hopmap.location.PositionPolicy.displayTimestamp(p).ifEmpty { "?" })
        val acc = p?.optDouble("accuracy_m", Double.NaN)?.takeIf { !it.isNaN() && it > 0 }
        val accLabel = if (acc != null) getString(R.string.accuracy_plus_minus, acc) else null
        highlightPolygon?.let { m.removePolygon(it) }
        neighbourMarker?.let { m.removeMarker(it) }
        neighbourMarker = null
        // UI-A3b: the animal (My icon) sits on the pad of this point (a stay is one pad); the default pin only without a pond.
        val g = traceGeom
        val pk = if (padIndex >= 0) padIndex else g?.padOfRow?.getOrNull(index) ?: -1
        val pad = g?.pads?.getOrNull(pk)
        val title = icon + getString(R.string.trace_time_at, ts)
        if (pad != null) {
            curPad = pk
            moveFrog(pad, animateFrom, title, accLabel ?: "")
        } else {
            highlightMarker?.let { m.removeMarker(it) }
            highlightMarker = m.addMarker(MarkerOptions().position(ll).title(title).snippet(accLabel ?: ""))
        }
        if (acc != null) {
            highlightPolygon = m.addPolygon(
                PolygonOptions()
                    .addAll(circlePoints(ll, acc))
                    .fillColor(0x2633AAFF)
                    .strokeColor(0x9933AAFF.toInt())
            )
        }
        // OF-C6: the time and the accuracy only (the picture in front of the time says how the phone moved).
        binding.tvTraceTime.text = if (accLabel != null) "$icon$ts  $accLabel" else "$icon$ts"
    }

    /** The picture of an effective activity (the mode of the trip, or "stopped" at a place). */
    private fun activityIcon(mode: String): String = when (mode) {
        "stopped" -> "🧍 "
        "walk" -> "🚶 "
        "run" -> "🏃 "
        "bike" -> "🚲 "
        "train" -> "🚆 "
        "bus" -> "🚌 "
        "tram" -> "🚊 "
        "vehicle", "car", "other_vehicle" -> "🚗 "
        else -> ""
    }

    /** OF-B6: the name shown for a phone: its username, else a plain word. [styleKey] see [StyleKeys]. */
    private fun nameOf(styleKey: String, p: JSONObject?, accounts: Collection<String>): String = when {
        styleKey == StyleKeys.SELF -> SecureStore.loadOwnUsername(this).ifEmpty { getString(R.string.phones_this_phone) }
        styleKey.startsWith("own:") -> io.github.vipemee.hopmap.sync.GroupUsername.read(p) ?: getString(R.string.phones_my_other_phone)
        else -> io.github.vipemee.hopmap.sync.GroupUsername.read(p) ?: if (styleKey in accounts) styleKey else getString(R.string.phones_member, styleKey.take(4))
    }

    /** OF-B7: the Murena account behind that name; [styleKey] is that account for a member of the group. */
    private fun accountLine(styleKey: String, accounts: Collection<String>): String {
        val login = if (styleKey.startsWith("own:")) SecureStore.loadAccount(this)?.login else styleKey.takeIf { it in accounts }
        return when {
            login != null -> getString(R.string.map_account, login)
            styleKey.startsWith("own:") -> getString(R.string.username_no_account)
            else -> getString(R.string.map_account_unknown)
        }
    }

    /**
     * Motion-type icon for a point, shown next to the datetime when it is clicked:
     * from the point's own "movement" property (stamped at acquisition); for older
     * points or other members' points without it, derived from speed_mps with the
     * same thresholds as the movement state machine. Empty when undeterminable.
     */
    private fun motionIcon(p: JSONObject?): String {
        if (p == null) return ""
        val fromLabel = p.optString("movement", "")
        val state = when (fromLabel) {
            "vehicle" -> io.github.vipemee.hopmap.location.MovementState.VEHICLE
            "walking" -> io.github.vipemee.hopmap.location.MovementState.WALKING
            "stopped" -> io.github.vipemee.hopmap.location.MovementState.STOPPED
            else -> {
                // MV9: the speed of a non-GPS fix is ignored
                if (!io.github.vipemee.hopmap.location.SpeedSource.trusted(p.optString("provider", "").ifEmpty { null })) return ""
                val speed = p.optDouble("speed_mps", Double.NaN)
                if (speed.isNaN() || speed < 0) return ""
                when {
                    speed >= SecureStore.loadVehicleSpeedMps(this) -> io.github.vipemee.hopmap.location.MovementState.VEHICLE
                    speed >= SecureStore.loadWalkingSpeedMps(this) -> io.github.vipemee.hopmap.location.MovementState.WALKING
                    else -> io.github.vipemee.hopmap.location.MovementState.STOPPED
                }
            }
        }
        return when (state) {
            io.github.vipemee.hopmap.location.MovementState.VEHICLE -> "🚗 "
            io.github.vipemee.hopmap.location.MovementState.WALKING -> "🚶 "
            io.github.vipemee.hopmap.location.MovementState.STOPPED -> "🧍 "
        }
    }

    /** Human-readable age of a point ("5 min ago") from its displayed-datetime epoch ms; null when unknown. */
    private fun lastSeenLabel(tsMs: Long): String? {
        if (tsMs <= 0) return null
        val ageS = ((System.currentTimeMillis() - tsMs) / 1000).coerceAtLeast(0)
        return when {
            ageS < 60 -> getString(R.string.last_seen_seconds_ago, ageS)
            ageS < 3600 -> getString(R.string.last_seen_min_ago, ageS / 60)
            ageS < 86400 -> getString(R.string.last_seen_hour_ago, ageS / 3600)
            else -> getString(R.string.last_seen_day_ago, ageS / 86400)
        }
    }

    /**
     * Local display: timestamps are stored in UTC (ISO-8601 'Z') and shown
     * in the device's time zone (local delta).
     */
    private fun formatLocalTs(isoUtc: String): String {
        return try {
            val parser = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            val date = parser.parse(isoUtc) ?: return isoUtc
            java.text.SimpleDateFormat(getString(R.string.fmt_date_time), Locale.getDefault())
                .apply { timeZone = java.util.TimeZone.getDefault() }
                .format(date)
        } catch (e: Exception) {
            isoUtc
        }
    }

    /** UI-A3b: an epoch-ms time in the same local format as [formatLocalTs]. */
    private fun formatLocalMs(ms: Long): String =
        java.text.SimpleDateFormat(getString(R.string.fmt_date_time), Locale.getDefault()).apply { timeZone = java.util.TimeZone.getDefault() }.format(java.util.Date(ms))

    private fun drawPoints(points: JSONArray) {
        lastPoints = points
        refreshCarButton() // DS5: the car may have left, or been parked, while the map stayed open
        // OF-C3: live positions belong to the live view. Drawn over a trace they removed its layers, and took its one camera fit.
        if (traceMode) return
        val m = map ?: return
        clearPointLayers()

        val all = mutableListOf<LatLng>()
        try {
            // One dot per user: several devices of the same account publish with different
            // memberIds — keep only the most recent point per account.
            // EXCEPT for MY OWN account: my other device is shown as its own dot (this device
            // is "self"), otherwise two phones of one account could never be told apart.
            val group = GroupSync.active(this)
            val accounts = group?.members.orEmpty().filter { it.account.isNotEmpty() }.associate { it.id.lowercase() to it.account }
            // As the group lists it: the sign-in name can be an e-mail address, unlike the account of the other members.
            val memberIds = group?.members.orEmpty().map { it.id.lowercase() }.toSet()
            val ownAccount = group?.let { accounts[it.memberId.lowercase()] } ?: SecureStore.loadAccount(this)?.login
            val newestByUser = linkedMapOf<String, Int>()
            for (i in 0 until points.length()) {
                val f = points.optJSONObject(i) ?: continue
                val p = f.optJSONObject("properties")
                val sender = p?.optString(GroupPositions.SENDER, "")?.ifEmpty { null }
                if (group != null && !StyleKeys.belongs(sender, memberIds + group.memberId.lowercase())) continue // someone who left, or another group
                val account = when {
                    group == null || sender == null -> null
                    sender.equals(group.memberId, ignoreCase = true) -> ownAccount
                    else -> accounts[sender.lowercase()] ?: sender
                }
                val key = StyleKeys.keyOf(account, sender, ownAccount, group?.memberId)
                val ts = io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(f.toString())
                val prev = newestByUser[key]
                if (prev == null || ts >= io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(points.optJSONObject(prev).toString())) {
                    newestByUser[key] = i
                }
            }
            // Stable animal per device (persisted): this phone = 0, then first free style.
            val gid = group?.id ?: ""
            val styles = SecureStore.loadMemberStyles(this, gid).toMutableMap()
            var stylesChanged = styles.remove(StyleKeys.UNKNOWN) != null // the look an unsigned point had taken
            deviceRows.clear()
            hiddenDevices = SecureStore.loadHiddenDevices(this, gid)
            val density = resources.displayMetrics.density
            // U7-2/U7-3: my own choice, and in a group the wishes of the others with the "joined first keeps it" rule.
            val solo = gid.isEmpty()
            val ownChoice = SecureStore.loadOwnStyle(this)
            drawnOwnStyle = ownChoice
            val resolved: Map<String, Int> = if (solo) emptyMap() else {
                val entries = LinkedHashMap<String, StyleAssignment.Entry>()
                for ((sk, i) in newestByUser.entries.sortedBy { it.value }) {
                    val props = points.getJSONObject(i).optJSONObject("properties")
                    entries[sk] = if (sk == StyleKeys.SELF) StyleAssignment.Entry(sk, ownChoice, SecureStore.loadGroupJoinedAt(this, gid))
                    else StyleAssignment.Entry(sk, StyleAssignment.desiredOf(props, AnimalStyles.STYLES.size), StyleAssignment.joinedOf(props))
                }
                StyleAssignment.resolve(entries.values.toList(), styles, AnimalStyles.STYLES.size)
            }
            for ((styleKey, i) in newestByUser.entries.sortedBy { it.value }) {
                val styleIdx = if (solo) StyleKeys.styleFor(styleKey, styles, true, AnimalStyles.STYLES.size, ownChoice)
                else resolved[styleKey] ?: StyleKeys.styleFor(styleKey, styles, false, AnimalStyles.STYLES.size)
                if (styles[styleKey] != styleIdx) {
                    styles[styleKey] = styleIdx
                    stylesChanged = true
                }
                val f = points.getJSONObject(i)
                val c = f.getJSONObject("geometry").getJSONArray("coordinates")
                val ll = LatLng(c.getDouble(1), c.getDouble(0))
                // FB2: a member's old place sent again keeps its own time, in the phones list as in the bubble.
                val placeMs = if (group != null && styleKey != StyleKeys.SELF) RefreshWait.snapshot(f).placeAt
                else io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(f.toString())
                deviceRows.add(
                    DeviceRow(
                        styleKey, styleIdx, ll, placeMs,
                        nameOf(styleKey, f.optJSONObject("properties"), accounts.values), accountLine(styleKey, accounts.values),
                        { if (styleKey == StyleKeys.SELF || group == null) null else presenceLine(f)?.second },
                    )
                )
                if (styleKey in hiddenDevices) continue
                all.add(ll)

                val p = f.optJSONObject("properties")
                // ST1, OF-C8: a problem adds a small warning badge and its sentence; a normal state or a hidden warning says nothing.
                val isOwn = styleKey == StyleKeys.SELF
                val name = nameOf(styleKey, p, accounts.values)
                val account = accountLine(styleKey, accounts.values)
                // Called again by the open bubble: every age, and "late", is that of the moment.
                fun describe(): MemberBubble.Text {
                    val presence = if (isOwn || group == null) null else presenceLine(f)
                    val still = presence != null && presence.first != MemberPresence.Kind.MOVING
                    // Kept (reused) points of this account show the replaced fix's datetime instead of their own.
                    // The motion-type icon identifies how the device was moving at that point.
                    // SB: a still member is not headed by the date of an old position.
                    val title = if (still) (name + " · " + motionIcon(p)).trim().removeSuffix(" ·")
                    else name + " · " + motionIcon(p) + (if (group != null && !isOwn && placeMs > 0L) formatLocalMs(placeMs)
                    else formatLocalTs(io.github.vipemee.hopmap.location.PositionPolicy.displayTimestamp(p).ifEmpty { "?" }))
                    val snippet = StringBuilder()
                    if (presence != null) snippet.append(presence.second).append("\n")
                    if (p != null) {
                        val acc = p.optDouble("accuracy_m", Double.NaN)
                        if (!acc.isNaN()) {
                            snippet.append(getString(R.string.accuracy_plus_minus, acc))
                        }
                        // "Last seen" age from the point's displayed datetime: a stale point
                        // (offline, no GPS) is distinguishable from a live one.
                        if (presence == null) {
                            lastSeenLabel(placeMs)
                                ?.let { snippet.append(" · ").append(it) }
                        }
                    }
                    snippet.append("\n").append(account)
                    val memberSentence = if (isOwn) null else memberSentence(p)
                    val statusText = if (isOwn) ownStatusText else memberSentence?.let { renderSentence(it) }
                    val warn = if (isOwn) ownStatusBadge else presence == null && memberSentence?.let { io.github.vipemee.hopmap.sync.StatusSentence.needsBadge(it) } == true
                    if (isOwn) ownSnippetBase = snippet.toString()
                    if (warn && statusText != null) snippet.append("\n").append(getString(R.string.map_warning_prefix)).append(" ").append(statusText)
                    if (isOwn && warn) snippet.append("\n").append(getString(R.string.map_warning_dismiss_hint))
                    return MemberBubble.Text(title, snippet.toString().trim(), presence?.first)
                }
                val text = describe()
                val badge = if (isOwn) ownStatusBadge else memberSentence(p)?.let { io.github.vipemee.hopmap.sync.StatusSentence.needsBadge(it) } == true
                val icon = org.maplibre.android.annotations.IconFactory.getInstance(this)
                    .fromBitmap(AnimalStyles.bitmap(styleIdx, density * 1.4f, badge = badge))
                val marker = m.addMarker(MarkerOptions().position(ll).title(text.title).snippet(text.snippet).icon(icon))
                markers.add(marker)
                if (isOwn) ownMarker = marker
                else if (group != null) {
                    members[marker.id] = MemberBubble.Member(styleKey, marker, RefreshWait.snapshot(f), ::describe)
                }

                // Heading arrow: when the fix carries a bearing, a small triangle is drawn
                // under the pin, pointing in the direction of movement.
                if (p != null && p.has("bearing_deg")) {
                    val b = p.optDouble("bearing_deg", Double.NaN)
                    if (!b.isNaN() && b >= 0) {
                        polygons.add(
                            m.addPolygon(
                                PolygonOptions()
                                    .addAll(arrowPoints(ll, b, 40.0))
                                    .fillColor(0xCC33AAFF.toInt())
                                    .strokeColor(0xFF33AAFF.toInt())
                            )
                        )
                    }
                }

                // Certainty circle (accuracy in meters): always shown, even for a
                // poor accuracy (e.g. network fix several km away).
                if (p != null) {
                    val acc = p.optDouble("accuracy_m", Double.NaN)
                    if (!acc.isNaN() && acc > 0) {
                        polygons.add(
                            m.addPolygon(
                                PolygonOptions()
                                    .addAll(circlePoints(ll, acc))
                                    .fillColor(0x2633AAFF)
                                    .strokeColor(0x9933AAFF.toInt())
                            )
                        )
                    }
                }
            }
            if (stylesChanged) SecureStore.saveMemberStyles(this, gid, styles)
        } catch (e: Exception) {
            LogFile.log(TAG, "point display error: ${e.message}")
        }

        bubble?.onDrawn(members.values.toList(), groupsRead)

        // Auto-follow: on each new position, recenter, unless the user moved the map (the focus button re-enables it).
        (lastOwnLatLng ?: all.firstOrNull())?.let { moveMap(TraceCamera.Move.FOLLOW_OWN, "new position", 15.0, CameraUpdateFactory.newLatLngZoom(it, 15.0)) }
        // A4-12: an empty state on the map, not a Toast popping up at every refresh.
        binding.tvEmpty.visibility = if (all.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }

    /** Circle of radius radiusM around center, rendered as a polygon (48 vertices + closed ring). */
    /**
     * Small triangle centered on [center], pointing in direction [bearingDeg] (0 = north,
     * clockwise), [sizeM] meters long — the heading arrow under a pin.
     */
    private fun arrowPoints(center: LatLng, bearingDeg: Double, sizeM: Double): List<LatLng> {
        val lat0 = Math.toRadians(center.latitude)
        val lon0 = Math.toRadians(center.longitude)
        fun dest(bearingDeg: Double, distM: Double): LatLng {
            val brng = Math.toRadians(bearingDeg)
            val dr = distM / 6371000.0
            val lat = Math.asin(Math.sin(lat0) * Math.cos(dr) + Math.cos(lat0) * Math.sin(dr) * Math.cos(brng))
            val lon = lon0 + Math.atan2(
                Math.sin(brng) * Math.sin(dr) * Math.cos(lat0),
                Math.cos(dr) - Math.sin(lat0) * Math.sin(lat),
            )
            return LatLng(Math.toDegrees(lat), Math.toDegrees(lon))
        }
        // Tip ahead in the bearing direction, two base corners behind ±90°.
        return listOf(
            dest(bearingDeg, sizeM),
            dest(bearingDeg + 150, sizeM * 0.5),
            dest(bearingDeg - 150, sizeM * 0.5),
        )
    }

    private fun circlePoints(center: LatLng, radiusM: Double): List<LatLng> {
        val pts = mutableListOf<LatLng>()
        val n = 48
        val lat0 = Math.toRadians(center.latitude)
        val lon0 = Math.toRadians(center.longitude)
        val dr = radiusM / 6371000.0
        for (i in 0 until n) {
            val brng = 2 * Math.PI * i / n
            val lat = Math.asin(
                Math.sin(lat0) * Math.cos(dr) +
                    Math.cos(lat0) * Math.sin(dr) * Math.cos(brng)
            )
            val lon = lon0 + Math.atan2(
                Math.sin(brng) * Math.sin(dr) * Math.cos(lat0),
                Math.cos(dr) - Math.sin(lat0) * Math.sin(lat)
            )
            pts.add(LatLng(Math.toDegrees(lat), Math.toDegrees(lon)))
        }
        pts.add(pts[0])
        return pts
    }

    private fun initMap() {
        mapView.getMapAsync { m ->
            map = m
            // A manual pan (finger) or zoom cuts auto-follow.
            m.addOnMapLongClickListener { ll -> askMarkParking(ll); true } // D5-2: manual mark
            // UI-A3 / UI-A3b: in My trace a tap on a pad hops the animal there; elsewhere a tap on the left side hops back one pad,
            // on the right side forward (the side width is a setting, half the map by default). MapLibre calls this only for a
            // single tap that is not on a marker (the animal, a popup): pans, zooms and double taps never come here. A tap that only
            // closes an open popup does not hop.
            m.setOnMarkerClickListener { marker ->
                val member = if (traceMode) null else members[marker.id]
                if (member != null) openBubble(member) else { bubble?.close(); popupOpen = true }
                member != null
            }
            m.addOnCameraMoveListener { bubble?.place() }
            m.addOnMapClickListener { ll ->
                bubble?.close() // FW: a tap elsewhere closes the bubble
                if (!traceMode || traceData.size == 0) false
                else if (popupOpen) { popupOpen = false; false }
                else {
                    val sp = m.projection.toScreenLocation(ll)
                    val r = 14f * resources.displayMetrics.density
                    val hit = m.queryRenderedFeatures(android.graphics.RectF(sp.x - r, sp.y - r, sp.x + r, sp.y + r), LYR_TRACE_STAY_PADS, LYR_TRACE_PADS)
                        .mapNotNull { f ->
                            val k = f.getNumberProperty("i")?.toInt() ?: return@mapNotNull null
                            val pt = f.geometry() as? org.maplibre.geojson.Point ?: return@mapNotNull null
                            val s = m.projection.toScreenLocation(LatLng(pt.latitude(), pt.longitude()))
                            k to Math.hypot((s.x - sp.x).toDouble(), (s.y - sp.y).toDouble())
                        }
                        .minByOrNull { it.second }?.first
                    if (hit != null && hit != curPad) { hopToPad(hit); true }
                    else {
                        val side = io.github.vipemee.hopmap.auth.MvSettings.get(this, io.github.vipemee.hopmap.auth.MvSettings.TRACE_SIDE_PCT) / 100f
                        val z = io.github.vipemee.hopmap.trace.TraceHop.zone(sp.x, mapView.width.toFloat(), side)
                        if (z == 0) false else { hopTrace(z); true }
                    }
                }
            }
            m.setOnInfoWindowClickListener { marker -> if (marker == ownMarker && ownStatusBadge) { askDismissWarning(); true } else false } // F2
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == org.maplibre.android.maps.MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    if (camera.userGesture() && camera.inTrace) LogFile.log(TAG, "camera: moved by the user, zoom=${String.format(Locale.US, "%.1f", m.cameraPosition.zoom)}")
                }
            }
            // Reading the style from the APK zip on the main thread caused StrictMode
            // DiskReadViolations (ZipFile) and contributed to ANRs — load it on IO.
            uiScope.launch(Dispatchers.IO) {
                val styleJson = try {
                    loadAsset("osm-style.json")
                } catch (e: Exception) {
                    LogFile.log(TAG, "unreadable style: ${e.message}")
                    null
                }
                if (styleJson != null) {
                    withContext(Dispatchers.Main) {
                        m.setStyle(Style.Builder().fromJson(styleJson)) {
                            if (pendingTrace) showTrace() // opened from a day or from Stats: first, so that nothing live gets drawn or moves the map
                            refreshPositions()
                        }
                    }
                }
            }
        }
    }

    /** F2, OF-C8: the warning in full (from the popup or from the menu); the owner may hide it on the map, it comes back when the reason changes (see GaspPolicy.dismissKey). */
    private fun askDismissWarning() {
        val key = ownWarningKey ?: return
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.menu_warnings)
            .setMessage(ownStatusText)
            .setPositiveButton(if (ownStatusBadge) R.string.map_warning_keep else android.R.string.ok, null)
            .apply {
                if (ownStatusBadge) setNegativeButton(R.string.map_warning_dismiss) { _, _ ->
                    SecureStore.saveWarningDismissed(this@MapActivity, key)
                    uiScope.launch(Dispatchers.IO) { updateStatusLine() }
                }
            }
            .show()
    }

    private fun loadAsset(name: String): String {
        assets.open(name).use { input ->
            return String(input.readBytes(), Charsets.UTF_8)
        }
    }

    override fun onStart() {
        super.onStart()
        if (::mapView.isInitialized) mapView.onStart()
    }

    override fun onStop() {
        super.onStop()
        if (::mapView.isInitialized) mapView.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (::mapView.isInitialized) mapView.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::mapView.isInitialized) mapView.onSaveInstanceState(outState)
    }
}
