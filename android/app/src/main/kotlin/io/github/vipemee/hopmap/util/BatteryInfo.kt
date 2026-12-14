package io.github.vipemee.hopmap.util

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * MV6: the phone's own battery level and plugged state, for the hourly counters line and the export header. Read from the sticky
 * battery broadcast (no permission, no wake-up). It is a diagnostic of THIS phone: it is never shared with a group (OD-2).
 */
object BatteryInfo {

    class Info(val pct: Int?, val plugged: String)

    fun read(context: Context): Info = try {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val plug = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        Info(if (level >= 0 && scale > 0) level * 100 / scale else null, pluggedName(plug))
    } catch (e: Exception) {
        Info(null, "unknown")
    }

    fun pluggedName(plug: Int): String = when {
        plug and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "ac"
        plug and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "usb"
        plug and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "wireless"
        else -> "no"
    }

    /** `battery=87% plugged=no`, or `battery=? plugged=unknown`. */
    fun describe(context: Context): String = format(read(context))

    fun format(i: Info): String = "battery=${i.pct?.let { "$it%" } ?: "?"} plugged=${i.plugged}"
}
