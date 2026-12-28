package io.github.vipemee.hopmap.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.days.ActivityStyle

/** U3: the colour and picture of an activity on screen, the colour always taken from [ActivityStyle] (the one source), for the theme in use. */
internal object ActivityDots {

    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun color(ctx: Context, mode: String?): Int = ActivityStyle.color(mode, isNight(ctx))

    /** FB5: the picture of an activity; whoever shows it alone gives its word to TalkBack. */
    fun iconRes(mode: String?): Int = when (mode?.let { ActivityStyle.canonical(it) }) {
        "walk" -> R.drawable.ic_act_walk
        "run" -> R.drawable.ic_act_run
        "bike" -> R.drawable.ic_act_bike
        "vehicle" -> R.drawable.ic_act_vehicle
        "train" -> R.drawable.ic_act_train
        "bus" -> R.drawable.ic_act_bus
        "tram" -> R.drawable.ic_act_tram
        else -> R.drawable.ic_act_other
    }

    fun iconView(ctx: Context, mode: String?): ImageView = ImageView(ctx).apply {
        setImageResource(iconRes(mode))
        imageTintList = ColorStateList.valueOf(color(ctx, mode))
    }

    /** Puts the picture before the text of [tv]. */
    fun mark(tv: TextView, mode: String?, sizeDp: Int = 24) {
        val icon = AppCompatResources.getDrawable(tv.context, iconRes(mode))!!.mutate()
        icon.setTint(color(tv.context, mode))
        val px = tv.context.dp(sizeDp)
        icon.setBounds(0, 0, px, px)
        tv.setCompoundDrawablesRelative(icon, null, null, null)
        tv.compoundDrawablePadding = tv.context.dp(8)
    }
}
