package io.github.vipemee.hopmap.ui

import android.os.Bundle
import android.view.MenuItem
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.pairing.Pairing
import io.github.vipemee.hopmap.util.LogFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * OF-B9: "Associated device": pair or unpair the owner's own computer (desktop viewer, docs/PAIRING-V2.md). It was a button of
 * the Settings screen. Pairing needs a Murena account: the sealed copy travels through the owner's own storage.
 */
class AssociatedDeviceActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var tvState: TextView
    private lateinit var btnPair: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LogFile.init(this)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.device_title)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        tvState = TextView(this).apply { textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        btnPair = com.google.android.material.button.MaterialButton(this).apply { setOnClickListener { onPairTapped() } }
        box.addView(tvState)
        box.addView(TextView(this).apply { setText(R.string.device_help); textSize = 14f; setPadding(0, pad, 0, pad) })
        box.addView(btnPair)
        box.addView(DesktopAppLinks.view(this).apply { setPadding(0, pad * 2, 0, 0) })
        setContentView(ScrollView(this).apply { addView(box) })
        refreshPairingButton()
        handlePairingDeepLink(intent)
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refreshPairingButton()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    private fun onPairTapped() {
        when {
            Pairing.isPaired(this) -> confirmUnpair()
            SecureStore.loadAccount(this) == null -> androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.pair_desktop_title)
                .setMessage(R.string.device_needs_account)
                .setPositiveButton(R.string.welcome_login) { _, _ -> io.github.vipemee.pond.ui.LoginActivity.ask(this) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            else -> scanPairingQr()
        }
    }

    private fun refreshPairingButton() {
        val paired = Pairing.isPaired(this)
        tvState.setText(if (paired) R.string.device_state_paired else R.string.device_state_none)
        btnPair.setText(if (paired) R.string.unpair_desktop else R.string.pair_desktop)
    }


    /** In-app scanner: the ONLY way a pairing QR is accepted (A1-2). */
    private fun scanPairingQr() {
        com.google.zxing.integration.android.IntentIntegrator(this)
            .setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)
            .setPrompt(getString(R.string.pair_desktop_scan_prompt))
            .setBeepEnabled(false)
            .initiateScan()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        val result = com.google.zxing.integration.android.IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (result != null) {
            // Never log QR contents: the v2 QR carries the pairing secret (A1-10).
            result.contents?.let { onPairingQrScanned(it) }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    /** Scanned QR: parse it, then ask the user to confirm they started the pairing themselves. */
    private fun onPairingQrScanned(raw: String) {
        LogFile.log("AssociatedDeviceActivity", "pairing QR scanned")
        try {
            Pairing.parseQr(raw)
        } catch (e: IllegalArgumentException) {
            Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
            return
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.pair_desktop_title)
            .setMessage(R.string.pair_confirm_msg)
            .setPositiveButton(R.string.pair_confirm_ok) { _, _ -> startPairing(raw) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Step 1 on IO: answer the viewer, then show the code to compare. */
    private fun startPairing(raw: String) {
        // D9: the shared waiting indicator (the answer to the viewer is a network step).
        TaskProgress(this, uiScope).run(R.string.progress_pairing,
            work = { Pairing.start(this@AssociatedDeviceActivity, raw) },
            onDone = { pending -> showSasDialog(pending) },
            onError = { e ->
                LogFile.log("AssociatedDeviceActivity", "pairing failed: ${e.message}")
                Toast.makeText(this@AssociatedDeviceActivity, getString(R.string.pair_failed, e.message), Toast.LENGTH_LONG).show()
            })
    }

    /** Step 2: the user compares the code on both screens; only "Matches" publishes anything. */
    private fun showSasDialog(pending: Pairing.Pending) {
        if (isFinishing || isDestroyed) {
            uiScope.launch(Dispatchers.IO + NonCancellable) { Pairing.abort(applicationContext, pending) }
            return
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.pair_sas_title)
            .setMessage(getString(R.string.pair_sas_msg, pending.sas))
            .setCancelable(false)
            .setPositiveButton(R.string.pair_sas_match) { _, _ ->
                TaskProgress(this, uiScope).run(R.string.progress_pairing, work = {
                    withContext(NonCancellable) {
                        runCatching { Pairing.confirm(applicationContext, pending) }
                            .onFailure { LogFile.log("AssociatedDeviceActivity", "pairing seal failed: ${it.message}") }
                    }
                }, onDone = { ok ->
                    refreshPairingButton()
                    Toast.makeText(
                        this@AssociatedDeviceActivity,
                        if (ok.isSuccess) getString(R.string.pair_done) else getString(R.string.pair_failed, ok.exceptionOrNull()?.message),
                        Toast.LENGTH_LONG,
                    ).show()
                })
            }
            .setNegativeButton(R.string.pair_sas_mismatch) { _, _ ->
                uiScope.launch(Dispatchers.IO + NonCancellable) { Pairing.abort(applicationContext, pending) }
                Toast.makeText(this, R.string.pair_aborted, Toast.LENGTH_LONG).show()
            }
            .show()
    }

    private fun confirmUnpair() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.unpair_desktop)
            .setMessage(R.string.unpair_confirm_msg)
            .setPositiveButton(R.string.unpair_confirm_ok) { _, _ ->
                TaskProgress(this, uiScope).run(R.string.progress_unpair, work = {
                    withContext(NonCancellable) {
                        runCatching { Pairing.unpair(applicationContext) }
                            .onFailure { LogFile.log("AssociatedDeviceActivity", "unpair failed: ${it.message}") }
                    }
                }, onDone = { ok ->
                    refreshPairingButton()
                    Toast.makeText(
                        this@AssociatedDeviceActivity,
                        if (ok.isSuccess) R.string.unpair_done else R.string.unpair_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onNewIntent(intent: android.content.Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingDeepLink(intent)
    }

    /**
     * hopmap-pair: link opened from another app or a web page (anyone can fire one): it NEVER
     * pairs. It explains that pairing goes through the in-app scanner and offers to open it.
     */
    private fun handlePairingDeepLink(intent: android.content.Intent?) {
        val uri = intent?.data ?: return
        if (!Pairing.isPairingUri(uri.toString())) return
        intent.data = null
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.pair_desktop_title)
            .setMessage(R.string.pair_deeplink_msg)
            .setPositiveButton(R.string.pair_desktop_scan_qr) { _, _ -> scanPairingQr() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
