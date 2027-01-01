package io.github.vipemee.hopmap.ui

import android.content.Context
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.databinding.ActivityModesBinding
import io.github.vipemee.hopmap.location.AdaptiveInterval
import io.github.vipemee.hopmap.location.LocationForegroundService
import io.github.vipemee.hopmap.sync.DataMode
import io.github.vipemee.hopmap.sync.SyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/** M3-3: the two choices of the owner on one screen: how often the position is taken (battery), and what is sent to Murena (data). */
class ModesActivity : AppCompatActivity() {
    private lateinit var binding: ActivityModesBinding
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var updating = false
    private var changing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityModesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.modes_title)
        binding.rgMode.setOnCheckedChangeListener { _, id ->
            val t = when (id) {
                R.id.rbAccurate -> AdaptiveInterval.ACCURATE
                R.id.rbEco -> AdaptiveInterval.ECO
                else -> return@setOnCheckedChangeListener
            }
            if (!updating && t != SecureStore.loadIntervalTargets(this)) { saveTargets(this, t); refresh() }
        }
        binding.rgData.setOnCheckedChangeListener { _, id ->
            if (updating || (id == R.id.rbMinimum) == DataMode.minimum(this)) return@setOnCheckedChangeListener
            if (id == R.id.rbMinimum) confirmMinimum() else change(getString(R.string.data_full_done)) { DataMode.toFull(applicationContext); true }
        }
        binding.tvNoAccount.visibility = if (SecureStore.loadAccount(this) == null) View.VISIBLE else View.GONE
        refresh()
    }

    private fun refresh() {
        updating = true
        val mode = AdaptiveInterval.modeOf(SecureStore.loadIntervalTargets(this))
        when (mode) {
            AdaptiveInterval.Mode.ACCURATE -> binding.rgMode.check(R.id.rbAccurate)
            AdaptiveInterval.Mode.ECO -> binding.rgMode.check(R.id.rbEco)
            AdaptiveInterval.Mode.CUSTOM -> binding.rgMode.clearCheck()
        }
        binding.tvModeCustom.visibility = if (mode == AdaptiveInterval.Mode.CUSTOM) View.VISIBLE else View.GONE
        binding.rgData.check(if (DataMode.minimum(this)) R.id.rbMinimum else R.id.rbFull)
        updating = false
    }

    /** The copies on Murena stay unless the box is ticked. */
    private fun confirmMinimum() {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val delete = CheckBox(this).apply {
            id = R.id.cbDeleteCopies
            text = getString(R.string.data_minimum_delete)
            visibility = if (SecureStore.loadAccount(this@ModesActivity) == null) View.GONE else View.VISIBLE
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(this@ModesActivity).apply { text = getString(R.string.data_minimum_confirm); textSize = 14f; setPadding(0, 0, 0, pad / 2) })
            addView(delete)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.data_minimum_title)
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton(R.string.data_minimum_ok) { _, _ ->
                val wipe = delete.isChecked
                change(getString(if (wipe) R.string.data_minimum_done_deleted else R.string.data_minimum_done)) { DataMode.toMinimum(applicationContext, wipe) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { if (!changing) refresh() }
            .show()
    }

    private fun change(done: String, work: () -> Boolean) {
        changing = true
        setDataEnabled(false)
        fun end(text: String) {
            changing = false
            if (isDestroyed) return
            setDataEnabled(true)
            refresh()
            binding.tvDataStatus.text = text
        }
        TaskProgress(this, uiScope).run(R.string.data_changing, work = { withContext(NonCancellable) { work() } },
            onDone = { end(if (it) done else getString(R.string.data_minimum_done_pending)) },
            onError = { e -> end(""); TaskProgress(this, uiScope).fail(R.string.data_changing, e) })
    }

    private fun setDataEnabled(on: Boolean) { binding.rbFull.isEnabled = on; binding.rbMinimum.isEnabled = on }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != android.R.id.home) return super.onOptionsItemSelected(item)
        finish()
        return true
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    companion object {
        fun nameOf(mode: AdaptiveInterval.Mode): Int = when (mode) {
            AdaptiveInterval.Mode.ACCURATE -> R.string.mode_name_accurate
            AdaptiveInterval.Mode.ECO -> R.string.mode_name_eco
            AdaptiveInterval.Mode.CUSTOM -> R.string.mode_name_custom
        }

        fun saveTargets(context: Context, t: AdaptiveInterval.Targets) {
            val app = context.applicationContext
            SecureStore.saveIntervalTargets(app, t)
            SecureStore.logEvent(app, "position_targets", "vehicle=${t.vehicleMs / 1000}s walking=${t.walkingMs / 1000}s stopped=${t.stoppedMs / 1000}s")
            // The wait that is running was planned with the old delay (up to an hour): start a cycle now, it plans the next one.
            if (LocationForegroundService.running) LocationForegroundService.cycles.poke()
            else thread { SyncScheduler.enqueue(app) }
        }
    }
}
