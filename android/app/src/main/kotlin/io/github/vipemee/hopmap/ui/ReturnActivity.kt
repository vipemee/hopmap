package io.github.vipemee.hopmap.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.doOnPreDraw
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.DaysGpx
import io.github.vipemee.hopmap.days.DayText
import io.github.vipemee.hopmap.days.Direction
import io.github.vipemee.hopmap.days.Fix
import io.github.vipemee.hopmap.days.ParkingRecorder
import io.github.vipemee.hopmap.days.ReturnGpx
import io.github.vipemee.hopmap.days.ReturnParams
import io.github.vipemee.hopmap.days.ReturnPath
import io.github.vipemee.hopmap.days.SpokenPace
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.hopmap.group.MeetingSync
import io.github.vipemee.hopmap.location.LocationProvider
import io.github.vipemee.hopmap.location.PositionGate
import io.github.vipemee.hopmap.sync.StatusSentence
import io.github.vipemee.hopmap.util.LogFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import java.io.File
import java.time.ZoneId
import java.util.Locale

/**
 * GT: the arrow screen has two uses: a way back along recorded steps (D8, below), and the straight direction to one [DirectionTarget]
 * (the parking, a place of the map, a member of the group), without any recorded point: one arrow, one distance.
 *
 * D8: the arrow screen ("come back on my steps"). One big arrow towards the next point of the reversed path, the distance
 * to that point, the distance left, a sentence when the user is off the path, the path on a plain map below.
 *
 * Costs: the screen is kept on and a short fix lease (one fix every few seconds, setting) runs ONLY while the screen is open
 * (released in onPause); the heading sensor is registered only while resumed. Nothing is recorded by this screen, every fix is
 * judged by the F2 rule (PositionGate, not committed), no new permission, no network of its own (the map layer is the same
 * style as the map screen, drawn over a plain background).
 */
class ReturnActivity : AppCompatActivity(), SensorEventListener {

    companion object {
        const val EXTRA_FROM_MS = "from_ms"
        const val EXTRA_TO_MS = "to_ms"
        const val EXTRA_LABEL = "label"
        const val EXTRA_CAR = "car"
    }

    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val zone: ZoneId = ZoneId.systemDefault()
    private lateinit var params: ReturnParams

    private lateinit var arrow: ArrowView
    private lateinit var tvNext: TextView
    private lateinit var tvLeft: TextView
    private lateinit var tvMsg: TextView
    private lateinit var mapBox: FrameLayout
    private var mapView: org.maplibre.android.maps.MapView? = null
    private var map: MapLibreMap? = null

    /** The stored fixes in time order (the car point first in car mode) and the path walked back (reversed, simplified). */
    private var fixes: List<Fix> = emptyList()
    private var path: List<ReturnPath.P> = emptyList()
    private var label = ""
    private var carMode = false
    private var straightArrow = false
    private var loaded = false

    private var idx = 0
    private var posLat = Double.NaN
    private var posLon = Double.NaN
    private var posAcc = 0.0
    private var progress: ReturnPath.Progress? = null
    private var arrived = false
    private var firstCameraDone = false

    private var lease: AutoCloseable? = null
    private lateinit var sensors: SensorManager
    private var headingSensor = false
    private var headingDeg: Double? = null
    private var declination = 0f
    private var courseDeg: Double? = null
    private var courseAt = 0L
    private val rot = FloatArray(9)
    private val rotScreen = FloatArray(9)
    private val rotRemapped = FloatArray(9)
    private val orient = FloatArray(3)
    private val accel = FloatArray(3)
    private val magnet = FloatArray(3)
    private var haveAccel = false
    private var haveMagnet = false
    private var lastUiAt = 0L

    /** GT: null for a way back along recorded steps. */
    private var goal: DirectionTarget? = null
    /** Where [goal] is now; null when it is not known (any more). */
    private var target: ReturnPath.P? = null
    private var direction: Direction.State? = null
    private var allowed = true
    private lateinit var pace: SpokenPace
    private val words by lazy { MemberWords(this) }
    private var tvMember: TextView? = null
    /** The position of the member as last read, and what became of the request for a fresh one. */
    private var member: JSONObject? = null
    private var request: RefreshWait? = null
    private var meeting: MeetingSync.Shown? = null
    /** The group was read since the screen came back: a member without a position has none on the server either. */
    private var groupRead = false
    private var followJob: Job? = null
    private var mapMovedByHand = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        carMode = intent.getBooleanExtra(EXTRA_CAR, false)
        goal = DirectionTarget.of(intent)
        title = when (val g = goal) {
            null -> getString(if (carMode) R.string.ret_title_car else R.string.ret_title)
            DirectionTarget.Parking -> getString(R.string.dir_title_car)
            is DirectionTarget.Point -> getString(R.string.dir_title_point)
            is DirectionTarget.Member -> getString(R.string.dir_title_member, g.name)
            is DirectionTarget.Meeting -> getString(R.string.meet_title)
        }
        // Kept on only while this screen is open (the flag goes with the window).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sensors = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        if (goal != null) buildDirectionScreen() else buildWayBackScreen()

        tvMsg.text = getString(R.string.ret_waiting)
        uiScope.launch {
            val first = withContext(Dispatchers.IO) {
                load()
                readPlace()
            }
            loaded = true
            if (goal != null) {
                onPlace(first)
                aim()
            } else {
                if (path.isEmpty()) { tvMsg.text = getString(R.string.ret_nothing); return@launch }
                if (straightArrow) tvMsg.text = getString(R.string.ret_straight)
                showNumbers()
            }
            if (!ready) return@launch
            startMapWhenReady()
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) startGuidance()
        }
    }

    /** There is something to guide to (a member may have a position again later). */
    private val ready: Boolean
        get() = loaded && (if (goal != null) target != null || goal.isRead else path.isNotEmpty())

    /** Where it is has to be read again and again. */
    private val DirectionTarget?.isRead get() = this is DirectionTarget.Member || this is DirectionTarget.Meeting

    private fun buildWayBackScreen() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        arrow = ArrowView(this)
        root.addView(arrow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200)))
        val numbers = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), 0, dp(8), 0) }
        tvNext = bigNumber(); tvLeft = bigNumber()
        numbers.addView(tvNext, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        numbers.addView(tvLeft, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(numbers)
        tvMsg = TextView(this).apply {
            textSize = 16f; gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(16), dp(4), dp(16), dp(4))
            setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        root.addView(tvMsg)
        mapBox = FrameLayout(this)
        root.addView(mapBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    /** GT4: the arrow, one distance, what there is to say, the map; beside each other in landscape. The words scroll with a large font. */
    private fun buildDirectionScreen() {
        // The way back stays portrait (manifest); here the compass follows the screen.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val height = resources.displayMetrics.heightPixels
        pace = SpokenPace(MvSettings.ms(this, MvSettings.DIR_SPEAK_S))
        arrow = ArrowView(this).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        tvNext = bigNumber().apply { textSize = 32f }
        tvMsg = message()
        val lines = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(tvMsg) }
        if (goal.isRead) tvMember = message().also { lines.addView(it) }
        val scroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((height * 0.3f).toInt(), MeasureSpec.AT_MOST))
        }.apply { addView(lines) }
        mapBox = FrameLayout(this)
        val full = ViewGroup.LayoutParams.MATCH_PARENT
        val guide = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(arrow, if (wide) LinearLayout.LayoutParams(full, 0, 1f) else LinearLayout.LayoutParams(full, minOf(dp(200), (height * 0.28f).toInt())))
            addView(tvNext, LinearLayout.LayoutParams(full, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(full, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            addView(guide, if (wide) LinearLayout.LayoutParams(0, full, 1f) else LinearLayout.LayoutParams(full, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(mapBox, if (wide) LinearLayout.LayoutParams(0, full, 1f) else LinearLayout.LayoutParams(full, 0, 1f))
        })
    }

    private fun message() = TextView(this).apply {
        textSize = 16f; gravity = Gravity.CENTER; setPadding(dp(16), dp(4), dp(16), dp(4))
        setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun bigNumber() = TextView(this).apply {
        textSize = 24f; gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(dp(4), dp(8), dp(4), dp(8))
    }

    // ------------------------------------------------------------------ data

    /** IO thread. The trace is read for a way back only. */
    private fun load() {
        params = SecureStore.loadReturnParams(this)
        when (val g = goal) {
            null -> loadWayBack()
            DirectionTarget.Parking -> target = ParkingRecorder.latest(this)?.let { ReturnPath.P(it.lat, it.lon) }
            is DirectionTarget.Point -> target = ReturnPath.P(g.lat, g.lon)
            is DirectionTarget.Member, is DirectionTarget.Meeting -> {} // see readPlace
        }
    }

    private fun loadWayBack() {
        val store = SecureStore.daysStore(this)
        val list = ArrayList<Fix>()
        if (carMode) {
            val rec = ParkingRecorder.latest(this)
            if (rec == null) { fixes = emptyList(); return }
            label = getString(R.string.ret_gpx_name_car)
            list.add(Fix(rec.at, rec.lat, rec.lon, rec.accM, null, null, null, null))
            // The walk that led away from the car: the reversed trace since the parking. A parking marked by hand has none.
            if (!rec.manual) list.addAll(DaysGpx.fixesBetween(store, rec.at + 1, System.currentTimeMillis()))
            straightArrow = list.size < 2
        } else {
            val from = intent.getLongExtra(EXTRA_FROM_MS, 0L)
            val to = intent.getLongExtra(EXTRA_TO_MS, 0L)
            label = getString(R.string.ret_gpx_name_trip, intent.getStringExtra(EXTRA_LABEL) ?: "")
            list.addAll(DaysGpx.fixesBetween(store, from, to))
        }
        fixes = list
        path = ReturnPath.simplify(ReturnPath.reverse(list), params.simplifyM)
        LogFile.log("Return", "way back loaded: ${list.size} points, ${path.size} after simplification, car=$carMode")
    }

    // ------------------------------------------------------------------ lifecycle: lease and sensors only while resumed

    override fun onResume() {
        super.onResume()
        mapView?.onResume()
        if (ready) startGuidance()
    }

    override fun onPause() {
        stopGuidance()
        mapView?.onPause()
        super.onPause()
    }

    override fun onStart() { super.onStart(); mapView?.onStart() }
    override fun onStop() { mapView?.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); mapView?.onLowMemory() }
    override fun onDestroy() {
        uiScope.cancel()
        mapView?.onDestroy()
        super.onDestroy()
    }

    private fun startGuidance() {
        if (arrived) return
        if (goal.isRead) follow()
        allowed = true
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            allowed = false
            tvMsg.text = getString(R.string.ret_no_permission); return
        }
        registerHeading()
        if (lease == null) {
            val ctx = applicationContext
            lease = LocationProvider.openLease(this, params.fixIntervalMs) { loc -> onRawFix(ctx, loc) }
        }
        // A very recent position of the app itself shows something at once, without waiting for the first lease fix.
        if (posLat.isNaN()) SecureStore.loadOwnLastPosition(this)?.let { io.github.vipemee.hopmap.days.FixParser.parse(it) }?.let {
            if (System.currentTimeMillis() - it.t < 30_000L) onPosition(it.lat, it.lon, it.acc, null)
        }
    }

    private fun stopGuidance() {
        followJob?.cancel()
        groupRead = false
        try { lease?.close() } catch (_: Exception) {}
        lease = null
        try { sensors.unregisterListener(this) } catch (_: Exception) {}
        haveAccel = false; haveMagnet = false
    }

    // ------------------------------------------------------------------ position

    /** Callback thread: the F2 rule decides; nothing is committed or stored. */
    private fun onRawFix(ctx: Context, loc: Location) {
        val verdict = PositionGate.check(ctx, LocationProvider.buildGeoJson(loc), commit = false)
        if (!verdict.accepted) return
        val acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 50.0
        val course = if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 0.5f) loc.bearing.toDouble() else null
        runOnUiThread { onPosition(loc.latitude, loc.longitude, acc, course, loc.altitude, loc.time) }
    }

    private fun onPosition(lat: Double, lon: Double, acc: Double, course: Double?, alt: Double = 0.0, timeMs: Long = System.currentTimeMillis()) {
        if (!ready || arrived) return
        posLat = lat; posLon = lon; posAcc = acc
        if (course != null) { courseDeg = course; courseAt = System.currentTimeMillis() }
        declination = try { GeomagneticField(lat.toFloat(), lon.toFloat(), alt.toFloat(), timeMs).declination } catch (_: Exception) { 0f }
        if (goal != null) return aim()
        val p = ReturnPath.progress(path, idx, lat, lon, acc, params.advanceM, params.lookahead)
        idx = p.next
        progress = p
        if (p.arrived) {
            arrived = true
            stopGuidance() // nothing more to find: release the lease and the sensors, the screen stays as it is
            tvMsg.text = getString(if (carMode) R.string.ret_arrived_car else R.string.ret_arrived)
        }
        refresh()
        updateMap()
    }

    // ------------------------------------------------------------------ GT: the straight direction

    /** This phone or the target is somewhere else: arrived or not, and where to turn. */
    private fun aim() {
        val t = target
        direction = if (t == null || posLat.isNaN()) null
        else Direction.of(posLat, posLon, posAcc, t, direction?.arrived == true, params.advanceM, MvSettings.get(this, MvSettings.DIR_LEAVE_M).toDouble())
        showDirection()
        updateMap()
    }

    private fun showDirection() {
        val g = goal ?: return
        val d = direction
        val h = heading()
        val turn = if (d != null && h != null) ReturnPath.relativeDeg(d.bearingDeg, h) else null
        arrow.state = when {
            d?.arrived == true -> ArrowView.State.ARRIVED
            turn == null -> ArrowView.State.NO_HEADING
            else -> ArrowView.State.POINTING
        }
        if (turn != null) arrow.angle = turn.toFloat()
        arrow.invalidate()
        say(tvNext, d?.let { DayText.distance(Math.round(it.distanceM)) } ?: "")
        val text = when {
            target == null -> when (g) {
                is DirectionTarget.Meeting -> getString(R.string.meet_over)
                is DirectionTarget.Member -> if (groupRead) getString(R.string.dir_member_gone, g.name) else getString(R.string.dir_member_waiting)
                else -> getString(R.string.dir_no_car)
            }
            !allowed -> getString(R.string.ret_no_permission)
            d == null -> getString(R.string.ret_waiting)
            d.arrived -> when (g) {
                DirectionTarget.Parking -> getString(R.string.ret_arrived_car)
                is DirectionTarget.Point -> getString(R.string.dir_arrived_point)
                is DirectionTarget.Meeting -> getString(R.string.meet_arrived)
                is DirectionTarget.Member -> getString(R.string.dir_arrived_member, g.name)
            }
            turn == null -> getString(R.string.ret_no_heading)
            g is DirectionTarget.Member -> "" // the age of the position is what counts there
            else -> getString(R.string.dir_straight)
        }
        say(tvMsg, text)
        // TalkBack reads the arrow by itself when its description changes: paced, not at each turn of the phone.
        val spoken = when {
            d == null || d.arrived -> text
            turn == null -> DayText.distance(Direction.spokenM(d.distanceM)) + ". " + text
            else -> getString(R.string.dir_spoken, getString(turnWord(Direction.turn(turn))), DayText.distance(Direction.spokenM(d.distanceM)))
        }
        pace.next(spoken, System.currentTimeMillis(), urgent = d == null || d.arrived)?.let { arrow.contentDescription = it }
    }

    private fun say(v: TextView, text: String) {
        if (v.text.toString() != text) v.text = text
        v.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun turnWord(t: Direction.Turn): Int = when (t) {
        Direction.Turn.AHEAD -> R.string.dir_ahead
        Direction.Turn.AHEAD_RIGHT -> R.string.dir_ahead_right
        Direction.Turn.RIGHT -> R.string.dir_right
        Direction.Turn.BEHIND_RIGHT -> R.string.dir_behind_right
        Direction.Turn.BEHIND -> R.string.dir_behind
        Direction.Turn.BEHIND_LEFT -> R.string.dir_behind_left
        Direction.Turn.LEFT -> R.string.dir_left
        Direction.Turn.AHEAD_LEFT -> R.string.dir_ahead_left
    }

    /**
     * GT3: while the screen is open, what the open map does for its group: asks for fresh positions (the request has its own limits, and
     * goes out only if this phone shares) and reads them at the pace of the map. A meeting point needs the second part only.
     */
    private fun follow() {
        val m = goal
        if (followJob?.isActive == true) return
        followJob = uiScope.launch {
            launch { while (isActive) { showMember(); delay(1000L) } } // the ages
            while (isActive) {
                try {
                    val (failure, position) = withContext(Dispatchers.IO) {
                        if (m is DirectionTarget.Member && GroupSync.active(this@ReturnActivity)?.id == m.groupId) GroupSync.requestWatch(this@ReturnActivity)
                        GroupSync.round(this@ReturnActivity) to readPlace()
                    }
                    if (failure == null) groupRead = true
                    onPlace(position)
                    aim()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogFile.log("Return", "following the target: ${LogFile.brief(e)}")
                }
                delay(SecureStore.loadMapPollMs(this@ReturnActivity))
            }
        }
    }

    /** What was last read of the target: the position of a member, or a meeting point. */
    private class Place(val member: JSONObject? = null, val meeting: MeetingSync.Shown? = null)

    private fun readPlace(): Place = when (val g = goal) {
        is DirectionTarget.Member -> Place(member = readMember(g))
        is DirectionTarget.Meeting -> Place(meeting = MeetingSync.shown(this).firstOrNull { it.group.id == g.groupId && it.meeting.id == g.id })
        else -> Place()
    }

    private fun onPlace(p: Place) {
        when (goal) {
            is DirectionTarget.Member -> onMember(p.member)
            is DirectionTarget.Meeting -> {
                meeting = p.meeting
                target = p.meeting?.meeting?.let { ReturnPath.P(it.lat, it.lon) }
                showMember()
            }
            else -> {}
        }
    }

    /** The newest known position of the member, as the map shows it; null when they share none, or are not in that group any more. */
    private fun readMember(m: DirectionTarget.Member): JSONObject? {
        val group = GroupSync.active(this)?.takeIf { it.id == m.groupId } ?: return null
        val points = GroupSync.positions(this, group)
        return MemberPoints.newest(points, MemberPoints.People.of(group) { SecureStore.loadAccount(this)?.login })[m.key]?.let(points::getJSONObject)
    }

    private fun onMember(position: JSONObject?) {
        member = position
        val at = position?.let(RefreshWait::snapshot)
        target = at?.let { ReturnPath.P(it.lat, it.lon) }
        val now = System.currentTimeMillis()
        val r = request
        if (at == null) request = null
        else if (r != null) r.update(at, groupRead, now)
        else request = RefreshWait(
            now, at, groupRead, SecureStore.isGroupSharingEnabled(this, (goal as DirectionTarget.Member).groupId),
            MvSettings.ms(this, MvSettings.MAP_FRESH_S), MvSettings.ms(this, MvSettings.MAP_WAIT_S),
        )
        showMember()
    }

    /** Who proposed the meeting point; or how old the member's position is, in the words of their bubble, and what their phone does with the request. */
    private fun showMember() {
        val v = tvMember ?: return
        meeting?.let { return say(v, words.meetingLine(it)) }
        val f = member ?: return say(v, "")
        val p = f.optJSONObject("properties")
        val presence = words.presenceLine(f)
        val lines = ArrayList<String>()
        val accuracy = p?.optDouble("accuracy_m", Double.NaN) ?: Double.NaN
        listOfNotNull(
            presence?.second ?: words.lastSeenLabel(RefreshWait.snapshot(f).placeAt)?.let { getString(R.string.dir_member_age, it) },
            if (accuracy.isNaN()) null else getString(R.string.accuracy_plus_minus, accuracy),
        ).joinToString(" · ").let(lines::add)
        if (presence == null) words.memberSentence(p)?.takeIf(StatusSentence::needsBadge)?.let { lines.add(getString(R.string.map_warning_prefix) + " " + words.renderSentence(it)) }
        request?.let { r ->
            val now = System.currentTimeMillis()
            r.expire(now)
            when (val line = BubbleLine.of(r, presence?.first, now)) {
                BubbleLine.WAITING, BubbleLine.NO_NEWER_PLACE, BubbleLine.REFUSED, BubbleLine.BUSY, BubbleLine.NOT_ASKED -> lines.add(getString(line.text!!))
                BubbleLine.NO_ANSWER, BubbleLine.NO_ANSWER_YET -> lines.add(getString(R.string.dir_no_answer))
                else -> {} // the age says it
            }
        }
        say(v, lines.filter { it.isNotEmpty() }.joinToString("\n"))
    }

    // ------------------------------------------------------------------ heading

    private fun registerHeading() {
        val rv = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (rv != null) {
            headingSensor = sensors.registerListener(this, rv, SensorManager.SENSOR_DELAY_UI)
        } else {
            val a = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val m = sensors.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
            headingSensor = a != null && m != null &&
                sensors.registerListener(this, a, SensorManager.SENSOR_DELAY_UI) && sensors.registerListener(this, m, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> SensorManager.getRotationMatrixFromVector(rot, e.values)
            Sensor.TYPE_ACCELEROMETER -> { System.arraycopy(e.values, 0, accel, 0, 3); haveAccel = true; if (!haveMagnet) return; if (!SensorManager.getRotationMatrix(rot, null, accel, magnet)) return }
            Sensor.TYPE_MAGNETIC_FIELD -> { System.arraycopy(e.values, 0, magnet, 0, 3); haveMagnet = true; if (!haveAccel) return; if (!SensorManager.getRotationMatrix(rot, null, accel, magnet)) return }
            else -> return
        }
        // The axes of the screen, not of the phone: they differ in landscape.
        @Suppress("DEPRECATION")
        when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(rot, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, rotScreen)
            Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(rot, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, rotScreen)
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(rot, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, rotScreen)
            else -> System.arraycopy(rot, 0, rotScreen, 0, rot.size)
        }
        // Phone held upright (screen towards the face): the azimuth is the direction the BACK of the phone points to.
        val upright = Math.abs(rotScreen[8]) < 0.7f
        val r = if (upright) { SensorManager.remapCoordinateSystem(rotScreen, SensorManager.AXIS_X, SensorManager.AXIS_Z, rotRemapped); rotRemapped } else rotScreen
        SensorManager.getOrientation(r, orient)
        val az = (Math.toDegrees(orient[0].toDouble()) + declination + 360.0) % 360.0
        val prev = headingDeg
        // Low-pass on the circle so the arrow does not tremble.
        headingDeg = if (prev == null) az else (prev + 0.25 * ReturnPath.relativeDeg(az, prev) + 360.0) % 360.0
        val now = System.currentTimeMillis()
        if (now - lastUiAt >= 80) { lastUiAt = now; refresh() }
    }

    /** The heading to use: the sensor, else the GPS course while it is fresh (moving), else none. */
    private fun heading(): Double? {
        if (headingSensor) headingDeg?.let { return it }
        val c = courseDeg
        if (c != null && System.currentTimeMillis() - courseAt < 10_000L) return c
        return null
    }

    // ------------------------------------------------------------------ display

    private fun showNumbers() {
        tvNext.text = ""; tvLeft.text = ""
    }

    private fun refresh() {
        if (goal != null) return showDirection()
        val p = progress ?: return
        if (p.arrived) {
            arrow.state = ArrowView.State.ARRIVED
            tvNext.text = ""; tvLeft.text = ""
            return
        }
        tvNext.text = getString(R.string.ret_to_next, DayText.distance(Math.round(p.toNextM)))
        tvLeft.text = getString(R.string.ret_left, DayText.distance(Math.round(p.leftM)))
        val h = heading()
        val b = p.bearingDeg
        if (h == null || b == null) {
            arrow.state = ArrowView.State.NO_HEADING
            tvMsg.text = getString(R.string.ret_no_heading)
        } else {
            arrow.state = ArrowView.State.POINTING
            arrow.angle = ReturnPath.relativeDeg(b, h).toFloat()
            val off = p.offPathM
            tvMsg.text = if (off > maxOf(params.offPathM, posAcc)) getString(R.string.ret_off_path, DayText.distance(Math.round(off)))
            else if (straightArrow) getString(R.string.ret_straight) else ""
        }
        arrow.invalidate()
    }

    /** The big arrow: rotated by the angle to turn (0 = straight ahead, positive = right). */
    private class ArrowView(ctx: Context) : View(ctx) {
        enum class State { NO_HEADING, POINTING, ARRIVED }
        var state = State.NO_HEADING
        var angle = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 6f }
        private val path = Path()

        init { contentDescription = null }

        override fun onDraw(c: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            val s = minOf(width, height) * 0.42f
            val col = context.attrColor(androidx.appcompat.R.attr.colorPrimary)
            fill.color = col; stroke.color = col
            when (state) {
                State.POINTING -> {
                    c.save(); c.rotate(angle, cx, cy)
                    path.reset()
                    path.moveTo(cx, cy - s)
                    path.lineTo(cx + s * 0.62f, cy + s * 0.15f)
                    path.lineTo(cx + s * 0.22f, cy + s * 0.15f)
                    path.lineTo(cx + s * 0.22f, cy + s)
                    path.lineTo(cx - s * 0.22f, cy + s)
                    path.lineTo(cx - s * 0.22f, cy + s * 0.15f)
                    path.lineTo(cx - s * 0.62f, cy + s * 0.15f)
                    path.close()
                    c.drawPath(path, fill)
                    c.restore()
                }
                State.NO_HEADING -> { fill.alpha = 60; c.drawCircle(cx, cy, s * 0.6f, fill); fill.alpha = 255 }
                State.ARRIVED -> { c.drawCircle(cx, cy, s * 0.8f, stroke); path.reset(); path.moveTo(cx - s * 0.4f, cy); path.lineTo(cx - s * 0.1f, cy + s * 0.35f); path.lineTo(cx + s * 0.45f, cy - s * 0.35f); c.drawPath(path, stroke) }
            }
        }
    }

    // ------------------------------------------------------------------ map layer

    private fun startMapWhenReady() {
        mapBox.doOnPreDraw {
            MapLibre.getInstance(this)
            val mv = org.maplibre.android.maps.MapView(this)
            mapView = mv
            mapBox.addView(mv)
            mv.onCreate(null)
            val st = lifecycle.currentState
            if (st.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) mv.onStart()
            if (st.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) mv.onResume()
            mv.getMapAsync { m ->
                map = m
                m.addOnCameraMoveStartedListener { reason -> if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) mapMovedByHand = true }
                uiScope.launch(Dispatchers.IO) {
                    val json = try { assets.open("osm-style.json").use { String(it.readBytes(), Charsets.UTF_8) } } catch (e: Exception) { null }
                    if (json == null) return@launch
                    withContext(Dispatchers.Main) { m.setStyle(Style.Builder().fromJson(json)) { s -> addLayers(s) } }
                }
            }
        }
    }

    private fun addLayers(s: Style) {
        // A plain background under the tiles: with no tiles (offline) the path still shows on a calm background.
        s.addLayerAt(BackgroundLayer("ret-bg").withProperties(PropertyFactory.backgroundColor("#EEF1EA")), 0)
        s.addSource(GeoJsonSource("ret-path", if (goal != null) emptyPoints() else lineJson(path)))
        s.addLayer(LineLayer("ret-path-line", "ret-path").withProperties(
            PropertyFactory.lineColor("#2962FF"), PropertyFactory.lineWidth(5f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)))
        s.addSource(GeoJsonSource("ret-next", emptyPoints()))
        s.addLayer(CircleLayer("ret-next-dot", "ret-next").withProperties(
            PropertyFactory.circleRadius(8f), PropertyFactory.circleColor("#FF6D00"),
            PropertyFactory.circleStrokeColor("#FFFFFF"), PropertyFactory.circleStrokeWidth(2f)))
        s.addSource(GeoJsonSource("ret-me", emptyPoints()))
        s.addLayer(CircleLayer("ret-me-dot", "ret-me").withProperties(
            PropertyFactory.circleRadius(9f), PropertyFactory.circleColor("#1B5E20"),
            PropertyFactory.circleStrokeColor("#FFFFFF"), PropertyFactory.circleStrokeWidth(3f)))
        if (goal == null) fitPath()
        updateMap()
    }

    private fun lineJson(path: List<ReturnPath.P>): String {
        val sb = StringBuilder("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
        val pts = if (path.size == 1) listOf(path[0], path[0]) else path
        pts.forEachIndexed { i, p -> if (i > 0) sb.append(','); sb.append(String.format(Locale.US, "[%.6f,%.6f]", p.lon, p.lat)) }
        return sb.append("]}}").toString()
    }

    private fun emptyPoints() = "{\"type\":\"FeatureCollection\",\"features\":[]}"

    private fun pointJson(lat: Double, lon: Double) =
        String.format(Locale.US, "{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%.6f,%.6f]}}", lon, lat)

    private fun fitPath() {
        val m = map ?: return
        if (path.isEmpty()) return
        val b = LatLngBounds.Builder()
        for (p in path) b.include(LatLng(p.lat, p.lon))
        if (!posLat.isNaN()) b.include(LatLng(posLat, posLon))
        try {
            if (path.size == 1 && posLat.isNaN()) m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(path[0].lat, path[0].lon), 17.0))
            else m.moveCamera(CameraUpdateFactory.newLatLngBounds(b.build(), dp(40)))
        } catch (_: Exception) {}
    }

    private fun updateMap() {
        val s = map?.style ?: return
        if (!s.isFullyLoaded) return
        if (!posLat.isNaN()) s.getSourceAs<GeoJsonSource>("ret-me")?.setGeoJson(pointJson(posLat, posLon))
        if (goal != null) return drawStraight(s)
        val nx = if (idx < path.size) path[idx] else null
        s.getSourceAs<GeoJsonSource>("ret-next")?.setGeoJson(if (nx != null) pointJson(nx.lat, nx.lon) else emptyPoints())
        if (!firstCameraDone && !posLat.isNaN()) { firstCameraDone = true; fitPath() }
    }

    /** GT: this phone, the target and the line between them; the map moves only when one of them is out of sight, never against the user. */
    private fun drawStraight(s: Style) {
        val t = target
        val me = if (posLat.isNaN()) null else ReturnPath.P(posLat, posLon)
        s.getSourceAs<GeoJsonSource>("ret-path")?.setGeoJson(if (t != null && me != null) lineJson(listOf(me, t)) else emptyPoints())
        s.getSourceAs<GeoJsonSource>("ret-next")?.setGeoJson(if (t != null) pointJson(t.lat, t.lon) else emptyPoints())
        val m = map ?: return
        if (t == null || mapMovedByHand) return
        val points = listOfNotNull(t, me).map { LatLng(it.lat, it.lon) }
        try {
            if (firstCameraDone && points.all { m.projection.visibleRegion.latLngBounds.contains(it) }) return
            firstCameraDone = me != null
            val bounds = LatLngBounds.Builder().includes(points + points).build()
            val fit = m.getCameraForLatLngBounds(bounds, intArrayOf(dp(40), dp(40), dp(40), dp(40)))
            val zoom = fit?.zoom?.takeIf { !it.isNaN() } ?: 17.0
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(fit?.target ?: bounds.center, minOf(zoom, 17.0)))
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ menu: GPX share, hand-off

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (goal == null) menu.add(0, 1, 0, R.string.ret_share_gpx).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(0, 2, 1, R.string.ret_open_other).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> { finish(); return true }
            1 -> { shareGpx(); return true }
            2 -> { openInOtherApp(); return true }
        }
        return super.onOptionsItemSelected(item)
    }

    /** D8-3: the reversed full line (lightly simplified) as GPX through the share sheet; nothing leaves unless the owner picks an app. */
    private fun shareGpx() {
        if (fixes.size < 2) { Toast.makeText(this, R.string.gpx_nothing, Toast.LENGTH_LONG).show(); return }
        TaskProgress(this, uiScope).run(R.string.progress_gpx, work = {
            val p = SecureStore.loadDayParams(this@ReturnActivity)
            val xml = ReturnGpx.gpx(fixes, label, p.hardGapS, params.simplifyM)
            val dir = File(cacheDir, "exports").apply { mkdirs() }
            dir.listFiles { f -> f.name.endsWith(".gpx") }?.forEach { it.delete() }
            File(dir, "hopmap-back-${System.currentTimeMillis() % 100000}.gpx").also { it.writeText(xml, Charsets.UTF_8) }
        }, onDone = { file ->
            val uri = FileProvider.getUriForFile(this@ReturnActivity, "io.github.vipemee.hopmap.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/gpx+xml"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.ret_share_gpx)))
        })
    }

    /**
     * D8-4: a user-triggered hand-off to any app the owner picks in the Android chooser. Default: a geo: link to the destination
     * (the start of the way back). Second option, labelled as a web link: a directions link with a few waypoints. The warning is
     * shown before anything is sent; nothing is handed over automatically.
     */
    private fun openInOtherApp() {
        val g = goal
        val dest = (if (g != null) target else path.lastOrNull()) ?: return
        val warning = when (g) {
            null -> getString(R.string.ret_open_warning)
            is DirectionTarget.Member -> getString(R.string.dir_open_warning_member, g.name)
            else -> getString(R.string.dir_open_warning)
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(4)) }
        box.addView(TextView(this).apply { text = warning; textSize = 15f; setPadding(0, 0, 0, dp(12)) })
        lateinit var dlg: AlertDialog
        val geo = com.google.android.material.button.MaterialButton(this).apply {
            text = getString(R.string.ret_open_geo)
            setOnClickListener { dlg.dismiss(); launchView(ReturnPath.geoUri(dest.lat, dest.lon)) }
        }
        box.addView(geo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))
        if (g == null && params.maxWaypoints > 0 && path.size >= 2) {
            val web = com.google.android.material.button.MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.ret_open_web, params.maxWaypoints)
                setOnClickListener { dlg.dismiss(); launchView(ReturnPath.directionsUrl(path, params.maxWaypoints)) }
            }
            box.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(8) })
            box.addView(TextView(this).apply { text = getString(R.string.ret_open_web_note); textSize = 13f; setPadding(0, dp(4), 0, 0) })
        }
        dlg = AlertDialog.Builder(this).setTitle(R.string.ret_open_title).setView(android.widget.ScrollView(this).apply { addView(box) }) // R6
            .setNegativeButton(R.string.ret_cancel, null).create()
        dlg.show()
    }
    private fun launchView(uri: String) {
        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri)), getString(R.string.ret_open_other))) }
        catch (e: Exception) { Toast.makeText(this, e.message ?: "?", Toast.LENGTH_SHORT).show() }
    }
}
