package io.github.vipemee.hopmap.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.widget.TextView
import io.github.vipemee.hopmap.days.ActivityStyle

/** U3: the colour of an activity on screen, always taken from [ActivityStyle] (the one source), for the theme in use. */
internal object ActivityDots {

    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun color(ctx: Context, mode: String?): Int = ActivityStyle.color(mode, isNight(ctx))

    /** A small filled circle in the colour of the activity (the label next to it says the activity: colour is never alone). */
    fun dot(ctx: Context, mode: String?, sizeDp: Int = 12): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color(ctx, mode))
        val px = ctx.dp(sizeDp)
        setSize(px, px)
    }

    /** Puts the dot before the text of [tv]. */
    fun mark(tv: TextView, mode: String?, sizeDp: Int = 12) {
        tv.setCompoundDrawablesRelativeWithIntrinsicBounds(dot(tv.context, mode, sizeDp), null, null, null)
        tv.compoundDrawablePadding = tv.context.dp(8)
    }
}
