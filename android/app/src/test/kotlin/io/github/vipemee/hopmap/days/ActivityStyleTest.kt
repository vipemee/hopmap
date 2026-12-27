package io.github.vipemee.hopmap.days

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import io.github.vipemee.pond.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** U3: the activity palette against the backgrounds the app really uses (read from the resources) and colour-vision deficiency. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ActivityStyleTest {

    /** The three surfaces text and marks sit on: the screen, a card or sheet, a selected or variant surface (colours of pond-kit). */
    private fun backgrounds(nightTheme: Boolean): List<Int> {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val theme = Configuration(app.resources.configuration).apply { uiMode = if (nightTheme) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO }
        return app.createConfigurationContext(theme).let { c -> listOf(R.color.hm_background, R.color.hm_surface, R.color.hm_surface_variant).map { c.getColor(it) } }
    }

    @Test
    fun `the two themes have different backgrounds`() = assertTrue(backgrounds(true).zip(backgrounds(false)).all { (night, day) -> luminance(night) < luminance(day) })

    // ---- maths

    private fun channel(i: Int, shift: Int): Double = ((i shr shift) and 0xFF) / 255.0
    private fun lin(c: Double) = if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
    private fun luminance(c: Int) = 0.2126 * lin(channel(c, 16)) + 0.7152 * lin(channel(c, 8)) + 0.0722 * lin(channel(c, 0))
    private fun contrast(a: Int, b: Int): Double { val x = luminance(a); val y = luminance(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05) }

    /** Machado, Oliveira and Fernandes 2009, severity 1.0, applied in linear RGB. */
    private val protan = arrayOf(doubleArrayOf(0.152286, 1.052583, -0.204868), doubleArrayOf(0.114503, 0.786281, 0.099216), doubleArrayOf(-0.003882, -0.048116, 1.051998))
    private val deutan = arrayOf(doubleArrayOf(0.367322, 0.860646, -0.227968), doubleArrayOf(0.280085, 0.672501, 0.047413), doubleArrayOf(-0.011820, 0.042940, 0.968881))
    private val tritan = arrayOf(doubleArrayOf(1.255528, -0.076749, -0.178779), doubleArrayOf(-0.078411, 0.930809, 0.147602), doubleArrayOf(0.004733, 0.691367, 0.303900))
    private val identity = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0))

    private fun simulate(c: Int, m: Array<DoubleArray>): DoubleArray {
        val l = doubleArrayOf(lin(channel(c, 16)), lin(channel(c, 8)), lin(channel(c, 0)))
        return DoubleArray(3) { r -> Math.min(1.0, Math.max(0.0, m[r][0] * l[0] + m[r][1] * l[1] + m[r][2] * l[2])) }
    }

    /** CIE L*a*b* (D65) of linear sRGB. */
    private fun lab(rgb: DoubleArray): DoubleArray {
        val x = 0.4124 * rgb[0] + 0.3576 * rgb[1] + 0.1805 * rgb[2]
        val y = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2]
        val z = 0.0193 * rgb[0] + 0.1192 * rgb[1] + 0.9505 * rgb[2]
        fun f(t: Double) = if (t > 0.008856) Math.cbrt(t) else 7.787 * t + 16.0 / 116
        val fx = f(x / 0.95047); val fy = f(y); val fz = f(z / 1.08883)
        return doubleArrayOf(116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz))
    }

    private fun deltaE(a: Int, b: Int, m: Array<DoubleArray>): Double {
        val p = lab(simulate(a, m)); val q = lab(simulate(b, m))
        return Math.sqrt((p[0] - q[0]) * (p[0] - q[0]) + (p[1] - q[1]) * (p[1] - q[1]) + (p[2] - q[2]) * (p[2] - q[2]))
    }

    // ---- tests

    /** Written here: a mark must reach 3:1 (the WCAG level for graphical objects) against every background of its theme. */
    private val minContrast = 3.0

    /** Written here: CIE76 colour difference between any two families after the simulation (above 2.3 is just noticeable; 10 is clearly apart). */
    private val minDeltaE = 10.0

    @Test
    fun `every family has at least 3 to 1 contrast against the real backgrounds of its theme`() {
        for (nightTheme in listOf(false, true)) {
            val bgs = backgrounds(nightTheme)
            assertEquals(3, bgs.size)
            for (f in ActivityStyle.families) for (bg in bgs) {
                val c = contrast(f.color(nightTheme), bg)
                assertTrue("${f.id} night=$nightTheme against #${Integer.toHexString(bg)}: $c", c >= minContrast)
            }
        }
    }

    @Test
    fun `the six families stay apart for normal vision and the three kinds of colour-vision deficiency`() {
        val sims = mapOf("normal" to identity, "protanopia" to protan, "deuteranopia" to deutan, "tritanopia" to tritan)
        for (nightTheme in listOf(false, true)) for ((name, m) in sims) {
            val fam = ActivityStyle.families
            var worst = Double.MAX_VALUE
            for (i in fam.indices) for (j in i + 1 until fam.size) {
                val d = deltaE(fam[i].color(nightTheme), fam[j].color(nightTheme), m)
                worst = Math.min(worst, d)
                assertTrue("${fam[i].id} vs ${fam[j].id} under $name night=$nightTheme: dE $d", d >= minDeltaE)
            }
            assertTrue("worst $name night=$nightTheme $worst", worst >= minDeltaE)
        }
    }

    @Test
    fun `the simulation itself behaves, a grey stays grey and the matrices are not the identity`() {
        val grey = 0xFF808080.toInt()
        for (m in listOf(protan, deutan, tritan)) {
            val s = simulate(grey, m)
            assertEquals(s[0], s[1], 0.02); assertEquals(s[1], s[2], 0.02)
        }
        assertTrue(deltaE(0xFFD55E00.toInt(), 0xFF009E73.toInt(), identity) > 40) // vermillion and green are far apart for normal vision
        assertTrue(deltaE(0xFFD55E00.toInt(), 0xFF009E73.toInt(), deutan) < deltaE(0xFFD55E00.toInt(), 0xFF009E73.toInt(), identity)) // and closer for a deuteranope
    }

    @Test
    fun `the ten activities map to the six families in fixed slot order`() {
        assertEquals(listOf("walk", "run", "bike", "vehicle", "car", "train", "bus", "tram", "other_vehicle", "other"), ActivityStyle.pickerModes)
        val slots = ActivityStyle.pickerModes.map { ActivityStyle.slot(it) }
        assertEquals(listOf(0, 1, 2, 3, 3, 4, 4, 4, 5, 5), slots)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), ActivityStyle.families.map { it.slot })
        assertEquals(6, ActivityStyle.families.map { it.light }.toSet().size)
        assertEquals(6, ActivityStyle.families.map { it.dark }.toSet().size)
        // The guess `vehicle` is a car, a train and a bus share one colour, anything unknown is grey.
        assertEquals(ActivityStyle.color("car", false), ActivityStyle.color("vehicle", false))
        assertEquals(ActivityStyle.color("train", true), ActivityStyle.color("tram", true))
        assertEquals(ActivityStyle.Family.OTHER, ActivityStyle.familyOf("unknown"))
        assertEquals(ActivityStyle.Family.OTHER, ActivityStyle.familyOf(null))
    }
}
