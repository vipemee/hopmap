package io.github.vipemee.hopmap.util

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore

/**
 * The readable name of this phone, published to the owner's own desktop viewer (never to a group): optional
 * field `deviceName` in the sealed viewer copy (base and delta) and in `status.sealed` (docs/STATUS-REPORT.md
 * section 2.1). Default: "Maker Model" built from android.os.Build; the owner can choose another one in Settings.
 * Pure helpers, tested on the JVM.
 */
object DeviceName {
    /** Contract limit (the viewer may cut a longer value); it is a format cap, not a tuning threshold. */
    const val MAX_LEN = 40

    /** "Samsung SM-G973F", "Fairphone FP6"; the maker is not repeated when the model already starts with it. */
    fun default(manufacturer: String?, model: String?): String {
        val make = manufacturer.orEmpty().trim()
        val mod = model.orEmpty().trim()
        val makeNice = if (make.isEmpty()) "" else make.replaceFirstChar { it.uppercase() }
        val joined = when {
            mod.isEmpty() -> makeNice
            makeNice.isEmpty() -> mod
            mod.startsWith(make, ignoreCase = true) -> mod.replaceFirstChar { it.uppercase() }
            else -> "$makeNice $mod"
        }
        return clean(joined).ifEmpty { "Android phone" }
    }

    /** Trimmed, control characters removed, runs of spaces collapsed, at most [MAX_LEN] characters. */
    fun clean(s: String?): String =
        s.orEmpty().filter { !it.isISOControl() }.replace(Regex("\\s+"), " ").trim().take(MAX_LEN).trim()

    /** The owner's choice when there is one, else the default. Never empty. */
    fun effective(custom: String?, manufacturer: String?, model: String?): String =
        clean(custom).ifEmpty { default(manufacturer, model) }

    fun current(context: Context): String =
        effective(SecureStore.loadDeviceNameCustom(context), android.os.Build.MANUFACTURER, android.os.Build.MODEL)
}
