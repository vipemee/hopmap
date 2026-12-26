package io.github.vipemee.hopmap.util

import android.content.Context
import java.util.Locale

/**
 * The strings and the locale for code that has no Context (the pure words of the Days screens, parsers...), so
 * that every visible word lives in res/values(-fr)/strings.xml. The app plugs the Android resources in at start
 * (HopMapApp); the JVM unit tests plug in values/strings.xml (TestStrings).
 */
object Tr {
    interface Source {
        val locale: Locale
        fun text(id: Int, args: Array<out Any>): String
        fun quantity(id: Int, count: Int, args: Array<out Any>): String
    }

    /** Until a source is installed a text reads as its id and arguments: never a crash, and a test notices it. */
    @Volatile var source: Source = object : Source {
        override val locale: Locale = Locale.US
        override fun text(id: Int, args: Array<out Any>) = "#$id" + args.joinToString("") { " $it" }
        override fun quantity(id: Int, count: Int, args: Array<out Any>) = text(id, args)
    }

    fun install(context: Context) {
        val app = context.applicationContext
        source = object : Source {
            // Read at each call: the language can change while the process lives (per-app language picker).
            override val locale: Locale get() = app.resources.configuration.locales[0]
            override fun text(id: Int, args: Array<out Any>) =
                if (args.isEmpty()) app.resources.getString(id) else app.resources.getString(id, *args)
            override fun quantity(id: Int, count: Int, args: Array<out Any>) = app.resources.getQuantityString(id, count, *args)
        }
    }

    val locale: Locale get() = source.locale

    fun s(id: Int, vararg args: Any): String = source.text(id, args)

    fun q(id: Int, count: Int, vararg args: Any): String = source.quantity(id, count, args)
}
