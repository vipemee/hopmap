package io.github.vipemee.hopmap.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.hopmap.group.HopMapHost
import io.github.vipemee.pond.ui.AnimalStyles
import io.github.vipemee.pond.ui.GroupsActivity
import io.github.vipemee.pond.ui.LoginActivity
import io.github.vipemee.hopmap.location.AdaptiveInterval
import io.github.vipemee.hopmap.location.StepCounter
import io.github.vipemee.hopmap.pairing.Pairing
import io.github.vipemee.hopmap.util.DeviceName

/**
 * OF-D1: the interactive guided tour, at the first launch and from the menu. Each page asks something or lets the user do the
 * real thing at once (choose alone or group, sign in, choose accurate or eco, associate the computer, set the name and icon,
 * give the authorisations), and always shows the present state. Nothing is recorded by the tour itself. The Map then points at
 * its real buttons ([CoachMarks]) when the tour ends with "Show me the map" (RESULT_OK).
 */
class TourActivity : AppCompatActivity() {

    private var page = TourPlan.Page.USE
    private var use = TourPlan.Use.SOLO
    private var asked: TourPlan.Need? = null

    private lateinit var progress: ProgressBar
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var back: MaterialButton
    private lateinit var next: MaterialButton

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val perm = permissionOf(asked)
        if (asked == TourPlan.Need.STEPS) SecureStore.saveStepsPromptDone(this, true)
        // Refused for good: Android shows no question any more, only its settings page can change it.
        if (!ok && perm != null && !shouldShowRequestPermissionRationale(perm)) openAppSettings()
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.tour_name)
        page = savedInstanceState?.getString("page")?.let { TourPlan.Page.valueOf(it) } ?: page
        use = savedInstanceState?.getString("use")?.let { TourPlan.Use.valueOf(it) }
            ?: if (GroupSync.active(this) != null) TourPlan.Use.GROUP else TourPlan.Use.SOLO
        asked = savedInstanceState?.getString("asked")?.let { TourPlan.Need.valueOf(it) }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = TourPlan.pages.size }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(20)); isFocusableInTouchMode = true }
        scroll = ScrollView(this).apply { addView(body) }
        back = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle)
        next = MaterialButton(this)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        bar.addView(back, LinearLayout.LayoutParams(0, dp(52), 1f))
        bar.addView(next, LinearLayout.LayoutParams(0, dp(52), 1f))
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(20), dp(12), dp(20), 0) })
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bar)
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) { goBack() }
        back.setOnClickListener { goBack() }
        next.setOnClickListener {
            commitFocus()
            val n = TourPlan.next(page)
            if (n == null) end(RESULT_OK) else show(n)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", page.name)
        outState.putString("use", use.name)
        asked?.let { outState.putString("asked", it.name) }
        super.onSaveInstanceState(outState)
    }

    /** Back from the sign-in, the pairing or a page of Android's settings: the states may have changed. */
    override fun onResume() {
        super.onResume()
        HopMapHost.justSignedIn = false // the tour goes on, and asks about recording at its end
        render()
    }

    override fun onPause() {
        commitFocus()
        super.onPause()
    }

    private fun commitFocus() { currentFocus?.clearFocus() }

    private fun goBack() {
        commitFocus()
        val p = TourPlan.previous(page)
        if (p == null) end(RESULT_CANCELED) else show(p)
    }

    private fun end(result: Int) {
        SecureStore.saveHelpTourShown(this, true)
        setResult(result)
        finish()
    }

    private fun show(p: TourPlan.Page) {
        page = p
        render()
        scroll.scrollTo(0, 0)
    }

    // ------------------------------------------------------------------ pages

    private fun render() {
        body.removeAllViews()
        progress.progress = TourPlan.pages.indexOf(page) + 1
        progress.contentDescription = getString(R.string.tour_progress, TourPlan.pages.indexOf(page) + 1, TourPlan.pages.size)
        back.setText(if (TourPlan.previous(page) == null) R.string.tour_skip else R.string.tour_back)
        next.setText(if (TourPlan.next(page) == null) R.string.tour_show_map else R.string.tour_next)
        when (page) {
            TourPlan.Page.USE -> pageUse()
            TourPlan.Page.ACCOUNT -> pageAccount()
            TourPlan.Page.PRIVACY -> pagePrivacy()
            TourPlan.Page.BATTERY -> pageBattery()
            TourPlan.Page.LOST_PHONE -> pageLostPhone()
            TourPlan.Page.YOU -> pageYou()
            TourPlan.Page.PERMISSIONS -> pagePermissions()
            TourPlan.Page.READY -> pageReady()
        }
    }

    private fun pageUse() {
        heading(R.string.tour_use_title)
        text(R.string.tour_use_intro)
        choice(R.string.tour_use_solo, R.string.tour_use_solo_text, use == TourPlan.Use.SOLO) { use = TourPlan.Use.SOLO; render() }
        choice(R.string.tour_use_group, R.string.tour_use_group_text, use == TourPlan.Use.GROUP) { use = TourPlan.Use.GROUP; render() }
        note(R.string.tour_use_note)
    }

    private fun pageAccount() {
        heading(R.string.tour_account_title)
        text(if (TourPlan.accountRequired(use)) R.string.tour_account_group else R.string.tour_account_solo)
        info(R.string.tour_account_without, R.string.tour_account_without_text)
        info(R.string.tour_account_with, R.string.tour_account_with_text)
        val login = SecureStore.loadAccount(this)?.login
        if (login != null) state(true, getString(R.string.username_account, login))
        else button(R.string.welcome_login) { LoginActivity.ask(this) }
        if (use == TourPlan.Use.GROUP && login != null) button(R.string.tour_open_group) { startActivity(Intent(this, GroupsActivity::class.java)) }
    }

    private fun pagePrivacy() {
        heading(R.string.tour_privacy_title)
        text(R.string.tour_privacy_intro)
        reveal(R.string.tour_who_murena, R.string.tour_who_murena_text)
        if (use == TourPlan.Use.GROUP) reveal(R.string.tour_who_group, R.string.tour_who_group_text)
        reveal(R.string.tour_who_computer, R.string.tour_who_computer_text)
        reveal(R.string.tour_who_authors, R.string.tour_who_authors_text)
        reveal(R.string.tour_who_map, R.string.tour_who_map_text)
        note(R.string.tour_privacy_note)
    }

    private fun pageBattery() {
        heading(R.string.tour_battery_title)
        text(R.string.tour_battery_intro)
        val t = SecureStore.loadIntervalTargets(this)
        fun pick(targets: AdaptiveInterval.Targets) { SecureStore.saveIntervalTargets(this, targets); render() }
        choice(R.string.tour_accurate, R.string.tour_accurate_text, AdaptiveInterval.modeOf(t) == AdaptiveInterval.Mode.ACCURATE) { pick(AdaptiveInterval.ACCURATE) }
        choice(R.string.tour_eco, R.string.tour_eco_text, AdaptiveInterval.modeOf(t) == AdaptiveInterval.Mode.ECO) { pick(AdaptiveInterval.ECO) }
        note(if (AdaptiveInterval.modeOf(t) == AdaptiveInterval.Mode.CUSTOM) R.string.mode_custom else R.string.tour_battery_note)
    }

    private fun pageLostPhone() {
        heading(R.string.tour_lost_title)
        text(R.string.tour_lost_text)
        body.addView(MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            setText(R.string.desktop_get_title); setOnClickListener { DesktopAppLinks.show(this@TourActivity) }
        }, full())
        when {
            Pairing.isPaired(this) -> state(true, getString(R.string.device_state_paired))
            SecureStore.loadAccount(this) == null -> state(false, getString(R.string.tour_lost_no_account))
            else -> {
                state(false, getString(R.string.device_state_none))
                button(R.string.tour_lost_button) { startActivity(Intent(this, AssociatedDeviceActivity::class.java)) }
            }
        }
        note(R.string.tour_lost_note)
    }

    private fun pageYou() {
        heading(R.string.tour_you_title)
        text(if (use == TourPlan.Use.GROUP) R.string.tour_you_group else R.string.tour_you_solo)
        val name = EditText(this).apply {
            setHint(R.string.username_hint); setSingleLine(); setText(SecureStore.loadOwnUsername(this@TourActivity))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters = arrayOf(android.text.InputFilter.LengthFilter(DeviceName.MAX_LEN))
            setOnFocusChangeListener { _, has -> if (!has) SecureStore.saveOwnUsername(this@TourActivity, text.toString()) }
        }
        body.addView(name, full())
        val i = SecureStore.loadOwnStyle(this)
        body.addView(TextView(this).apply {
            text = getString(R.string.set_my_icon_row, getString(AnimalStyles.style(i).nameRes))
            textSize = 16f; gravity = Gravity.CENTER_VERTICAL; minHeight = dp(64); compoundDrawablePadding = dp(12)
            setCompoundDrawablesRelativeWithIntrinsicBounds(android.graphics.drawable.BitmapDrawable(resources, AnimalStyles.bitmap(i, resources.displayMetrics.density * 1.2f)), null, null, null)
            setBackgroundResource(selectableBackground()); isClickable = true; isFocusable = true
            setOnClickListener { commitFocus(); MyIconDialog.show(this@TourActivity) { render() } }
        }, full())
        note(R.string.tour_you_note)
    }

    private fun pagePermissions() {
        heading(R.string.tour_perm_title)
        text(if (use == TourPlan.Use.GROUP) R.string.tour_perm_intro_group else R.string.tour_perm_intro_solo)
        for ((need, level) in TourPlan.needs(use, Build.VERSION.SDK_INT, StepCounter.present(this))) permissionCard(need, level)
    }

    private fun pageReady() {
        heading(R.string.tour_ready_title)
        val missing = TourPlan.needs(use, Build.VERSION.SDK_INT, StepCounter.present(this)).filter { it.second != TourPlan.Level.OPTIONAL && !granted(it.first) }
        val signedIn = SecureStore.loadAccount(this) != null
        state(true, getString(if (use == TourPlan.Use.GROUP) R.string.tour_use_group else R.string.tour_use_solo))
        state(signedIn || !TourPlan.accountRequired(use), getString(if (signedIn) R.string.tour_ready_account else R.string.username_no_account))
        state(missing.isEmpty(), if (missing.isEmpty()) getString(R.string.tour_ready_perms) else getString(R.string.tour_ready_perms_missing, missing.joinToString(", ") { getString(titleOf(it.first)) }))
        state(Pairing.isPaired(this), getString(if (Pairing.isPaired(this)) R.string.device_state_paired else R.string.device_state_none))
        text(R.string.tour_ready_text)
    }

    // ------------------------------------------------------------------ authorisations

    private fun titleOf(n: TourPlan.Need): Int = when (n) {
        TourPlan.Need.LOCATION -> R.string.tour_need_location
        TourPlan.Need.BACKGROUND -> R.string.tour_need_background
        TourPlan.Need.NOTIFICATIONS -> R.string.tour_need_notifications
        TourPlan.Need.UNRESTRICTED_BATTERY -> R.string.tour_need_battery
        TourPlan.Need.STEPS -> R.string.tour_need_steps
        TourPlan.Need.CAMERA -> R.string.tour_need_camera
    }

    private fun whyOf(n: TourPlan.Need): Int = when (n) {
        TourPlan.Need.LOCATION -> R.string.tour_need_location_why
        TourPlan.Need.BACKGROUND -> if (use == TourPlan.Use.GROUP) R.string.tour_need_background_why_group else R.string.tour_need_background_why
        TourPlan.Need.NOTIFICATIONS -> R.string.tour_need_notifications_why
        TourPlan.Need.UNRESTRICTED_BATTERY -> R.string.tour_need_battery_why
        TourPlan.Need.STEPS -> R.string.tour_need_steps_why
        TourPlan.Need.CAMERA -> R.string.tour_need_camera_why
    }

    private fun permissionOf(n: TourPlan.Need?): String? = when (n) {
        TourPlan.Need.LOCATION -> Manifest.permission.ACCESS_FINE_LOCATION
        TourPlan.Need.BACKGROUND -> if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACCESS_BACKGROUND_LOCATION else null
        TourPlan.Need.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
        TourPlan.Need.STEPS -> if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACTIVITY_RECOGNITION else null
        TourPlan.Need.CAMERA -> Manifest.permission.CAMERA
        TourPlan.Need.UNRESTRICTED_BATTERY, null -> null
    }

    private fun granted(n: TourPlan.Need): Boolean {
        if (n == TourPlan.Need.UNRESTRICTED_BATTERY) return (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
        if (n == TourPlan.Need.STEPS) return StepCounter.allowed(this)
        val p = permissionOf(n) ?: return true
        return ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    }

    private fun ask(n: TourPlan.Need) {
        asked = n
        when {
            n == TourPlan.Need.UNRESTRICTED_BATTERY -> try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (e: Exception) { openAppSettings() }
            // Android refuses "all the time" before the simple authorisation.
            n == TourPlan.Need.BACKGROUND && !granted(TourPlan.Need.LOCATION) -> Toast.makeText(this, R.string.tour_need_location_first, Toast.LENGTH_LONG).show()
            else -> {
                if (n == TourPlan.Need.STEPS) StepCounter.setEnabled(this, true)
                val p = permissionOf(n)
                if (p == null || granted(n)) render() else permission.launch(p)
            }
        }
    }

    private fun openAppSettings() {
        Toast.makeText(this, R.string.tour_need_in_settings, Toast.LENGTH_LONG).show()
        try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) } catch (e: Exception) { }
    }

    private fun permissionCard(n: TourPlan.Need, level: TourPlan.Level) {
        val ok = granted(n)
        val box = card(ok)
        box.addView(TextView(this).apply {
            text = getString(titleOf(n)) + " - " + getString(when (level) {
                TourPlan.Level.REQUIRED -> R.string.tour_level_required
                TourPlan.Level.RECOMMENDED -> R.string.tour_level_recommended
                TourPlan.Level.OPTIONAL -> R.string.tour_level_optional
            })
            textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        box.addView(TextView(this).apply { setText(whyOf(n)); textSize = 14f; setPadding(0, dp(4), 0, dp(4)) })
        if (ok) box.addView(TextView(this).apply { setText(R.string.tour_allowed); textSize = 14f; setTypeface(typeface, android.graphics.Typeface.BOLD) })
        else if (n == TourPlan.Need.CAMERA) box.addView(TextView(this).apply { setText(R.string.tour_camera_later); textSize = 14f })
        else box.addView(MaterialButton(this).apply { setText(R.string.tour_allow); contentDescription = getString(R.string.tour_allow) + ": " + getString(titleOf(n)); setOnClickListener { ask(n) } })
    }

    // ------------------------------------------------------------------ building blocks

    private fun full() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }

    private fun heading(res: Int) = body.addView(TextView(this).apply {
        setText(res); textSize = 24f; setTypeface(typeface, android.graphics.Typeface.BOLD)
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }, full())

    private fun text(res: Int) = body.addView(TextView(this).apply { setText(res); textSize = 16f }, full())

    private fun note(res: Int) = body.addView(TextView(this).apply {
        setText(res); textSize = 14f; setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }, full())

    private fun button(res: Int, tap: () -> Unit) = body.addView(MaterialButton(this).apply { setText(res); setOnClickListener { tap() } }, full())

    private fun state(ok: Boolean, what: String) = body.addView(TextView(this).apply {
        text = (if (ok) "✓  " else "–  ") + what; textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD)
    }, full())

    private fun card(selected: Boolean): LinearLayout {
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)) }
        body.addView(MaterialCardView(this).apply {
            radius = dp(12).toFloat()
            strokeWidth = dp(if (selected) 3 else 1)
            strokeColor = attrColor(if (selected) com.google.android.material.R.attr.colorPrimary else com.google.android.material.R.attr.colorOutline)
            addView(inner)
        }, full())
        return inner
    }

    private fun info(title: Int, text: Int) {
        val c = card(false)
        c.addView(TextView(this).apply { setText(title); textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD) })
        c.addView(TextView(this).apply { setText(text); textSize = 14f; setPadding(0, dp(4), 0, 0) })
    }

    /** A card to choose: the chosen one has a thick border and says so. */
    private fun choice(title: Int, text: Int, selected: Boolean, tap: () -> Unit) {
        val c = card(selected)
        c.addView(TextView(this).apply { this.text = (if (selected) "✓  " else "") + getString(title); textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD) })
        c.addView(TextView(this).apply { setText(text); textSize = 14f; setPadding(0, dp(4), 0, 0) })
        val card = c.parent as MaterialCardView
        card.isClickable = true; card.isFocusable = true
        card.contentDescription = getString(title) + ". " + getString(text) + if (selected) " " + getString(R.string.tour_chosen) else ""
        card.setOnClickListener { tap() }
    }

    /** A question that opens on its answer. */
    private fun reveal(question: Int, answer: Int) {
        val c = card(false)
        val a = TextView(this).apply { setText(answer); textSize = 14f; setPadding(0, dp(6), 0, 0); visibility = View.GONE }
        val q = TextView(this).apply { text = "+  " + getString(question); textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        c.addView(q); c.addView(a)
        val card = c.parent as MaterialCardView
        card.isClickable = true; card.isFocusable = true
        card.setOnClickListener {
            val open = a.visibility != View.VISIBLE
            a.visibility = if (open) View.VISIBLE else View.GONE
            q.text = (if (open) "–  " else "+  ") + getString(question)
        }
    }
}
