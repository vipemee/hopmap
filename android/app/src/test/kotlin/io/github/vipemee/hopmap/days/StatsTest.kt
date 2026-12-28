package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Random

/** D7-4: statistics merged from the day summaries (synthetic months, nothing real). */
class StatsTest {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }


    /** The tolerance of docs/DAYS.md section 6.1: a merged percentile is within one bin (1.0 km/h) of the exact one. */
    private val toleranceKmh = 1.0

    private class Sample(val kmh: Double, val s: Long)

    private val today = LocalDate.of(2026, 12, 12)

    /** Exact time-weighted percentile of raw samples: the smallest speed at which the cumulative time reaches p. */
    private fun exact(samples: List<Sample>, p: Double): Double {
        val sorted = samples.sortedBy { it.kmh }
        val total = sorted.sumOf { it.s }.toDouble()
        var cum = 0.0
        for (x in sorted) { cum += x.s; if (cum >= p * total) return x.kmh }
        return sorted.last().kmh
    }

    private fun trip(id: Long, mode: String, user: String?, samples: List<Sample>): Trip {
        val h = HashMap<Int, Long>()
        for (x in samples) Hist.add(h, x.kmh, x.s)
        val hs = Hist.sorted(h)
        val s = samples.sumOf { it.s }
        val m = Math.round(samples.sumOf { it.kmh / 3.6 * it.s })
        return Trip(id, id, id + s * 1000, mode, 0.8, user, m, s, m.toDouble() / s * 3.6, 0.0, 0.0, 0.0, hs, null, emptyList())
    }

    private fun day(date: String, trips: List<Trip>, steps: Long? = null, atLeast: Boolean = false): DaySummary {
        val (bm, mv, dist) = DayBuilder.aggregate(trips)
        return DaySummary(date, 0, 1, 0, true, atLeast, steps, Totals(mv, 0, 0, dist), bm, emptyList(), trips)
    }

    /** A walking day: speeds around 5 km/h; a vehicle day: a mix of jam, town and road; a bike day around 17 km/h. */
    private fun samplesFor(mode: String, r: Random, n: Int): List<Sample> = (0 until n).map {
        val kmh = when (mode) {
            "walk" -> Math.max(1.0, 5.0 + r.nextGaussian() * 1.2)
            "bike" -> Math.max(3.0, 17.0 + r.nextGaussian() * 4.0)
            else -> when (r.nextInt(4)) { 0 -> 3 + r.nextDouble() * 8; 1 -> 25 + r.nextGaussian() * 8; else -> 70 + r.nextGaussian() * 18 }
        }
        Sample(Math.min(kmh, 148.0), (5 + r.nextInt(25)).toLong())
    }

    @Test
    fun `merged percentiles over a month are within one bin of the exact ones`() {
        val r = Random(7)
        val all = HashMap<String, MutableList<Sample>>()
        val days = ArrayList<DaySummary>()
        for (i in 0 until 30) {
            val date = today.minusDays(i.toLong()).toString()
            val trips = ArrayList<Trip>()
            for ((k, mode) in listOf("walk", "vehicle", "bike").withIndex()) {
                if (r.nextInt(3) == 0) continue
                val smp = samplesFor(mode, r, 20 + r.nextInt(120))
                all.getOrPut(mode) { ArrayList() }.addAll(smp)
                trips.add(trip(1_000_000L * (i * 10 + k) + 1, mode, null, smp))
            }
            if (trips.isNotEmpty()) days.add(day(date, trips))
        }
        val s = StatsCalc.period(days, today, null, 95, 5)
        assertTrue(s.modes.size == 3)
        for (m in s.modes) {
            val raw = all[m.mode]!!
            assertEquals("typical ${m.mode}", exact(raw, 0.5), m.typicalKmh, toleranceKmh)
            assertEquals("fast ${m.mode}", exact(raw, 0.95), m.fastKmh, toleranceKmh)
            assertEquals("slow ${m.mode}", exact(raw, 0.05), m.slowKmh, toleranceKmh)
            // seconds and metres are exact sums, the mean is metres over seconds
            assertEquals(raw.sumOf { it.s }, m.seconds)
            assertEquals(raw.sumOf { it.kmh / 3.6 * it.s } / raw.sumOf { it.s } * 3.6, m.meanKmh, 0.2)
        }
        // a setting changes the fast percentile (90th): still within a bin
        val s90 = StatsCalc.period(days, today, null, 90, 10)
        for (m in s90.modes) {
            assertEquals(exact(all[m.mode]!!, 0.9), m.fastKmh, toleranceKmh)
            assertEquals(exact(all[m.mode]!!, 0.1), m.slowKmh, toleranceKmh)
        }
    }

    @Test
    fun `the slow figure is never zero and there is no maximum anywhere`() {
        val r = Random(3)
        val d = day(today.toString(), listOf(trip(1, "walk", null, samplesFor("walk", r, 100))))
        val m = StatsCalc.period(listOf(d), today, 7, 95, 5).modes.single()
        assertTrue(m.slowKmh > 0.5)
        assertTrue(m.slowKmh < m.typicalKmh && m.typicalKmh < m.fastKmh)
        // nothing named max in the model the screen reads
        assertFalse(ModeStats::class.java.declaredFields.any { it.name.lowercase().contains("max") })
        assertFalse(PeriodStats::class.java.declaredFields.any { it.name.lowercase().contains("max") })
    }

    @Test
    fun `week month and all are cut to the days that exist and labelled with the real number`() {
        val r = Random(5)
        val days = (0 until 12).map { day(today.minusDays(it.toLong()).toString(), listOf(trip(it * 100_000L + 1, "walk", null, samplesFor("walk", r, 30)))) }
        assertEquals(7, StatsCalc.period(days, today, 7, 95, 5).spanDays)
        assertEquals(7, StatsCalc.period(days, today, 7, 95, 5).daysWithData)
        val month = StatsCalc.period(days, today, 30, 95, 5)
        assertEquals(12, month.spanDays) // only 12 days exist: never "last 30 days"
        assertEquals(12, month.daysWithData)
        assertEquals(12, StatsCalc.period(days, today, null, 95, 5).spanDays)
        assertEquals("last 12 days", DayText.statsPeriod(12))
        assertEquals("today", DayText.statsPeriod(1))
        // week = less time than month
        assertTrue(StatsCalc.period(days, today, 7, 95, 5).modes.single().seconds < month.modes.single().seconds)
    }

    @Test
    fun `the owner's correction moves time to the chosen activity`() {
        val r = Random(9)
        val v = samplesFor("vehicle", r, 60)
        val d = day(today.toString(), listOf(trip(1, "vehicle", "bus", v), trip(2_000_000, "vehicle", null, v)))
        val s = StatsCalc.period(listOf(d), today, 7, 95, 5)
        assertEquals(setOf("bus", "vehicle"), s.modes.map { it.mode }.toSet())
        assertEquals(1, s.guessedTrips) // only the second one is still a guess
        assertEquals("Bus", DayText.statsLabel(s.modes.first { it.mode == "bus" }))
        assertEquals("Vehicle", DayText.statsLabel(s.modes.first { it.mode == "vehicle" }))
        // FB6: an old choice "car" is a vehicle, counted as chosen.
        val old = StatsCalc.period(listOf(day(today.toString(), listOf(trip(1, "vehicle", "car", v), trip(2_000_000, "vehicle", null, v)))), today, 7, 95, 5)
        assertEquals(listOf("vehicle"), old.modes.map { it.mode })
        assertEquals(1, old.guessedTrips)
        assertEquals(s.modes.sumOf { it.seconds }, old.modes.single().seconds)
    }

    @Test
    fun `days with gaps are counted but not put in words`() {
        val r = Random(11)
        val a = day(today.toString(), listOf(trip(1, "walk", null, samplesFor("walk", r, 30))), atLeast = true)
        val b = day(today.minusDays(1).toString(), listOf(trip(2_000_000, "walk", null, samplesFor("walk", r, 30))))
        val s = StatsCalc.period(listOf(a, b), today, 7, 95, 5)
        assertEquals(1, s.gapDays)
        assertTrue(s.atLeast)
        assertTrue(!DayText.statsTotals(s.modes.single()).contains("at least"))
        assertFalse(DayText.statsLimits(s).orEmpty().contains("gap"))
        val clean = StatsCalc.period(listOf(b), today, 7, 95, 5)
        assertFalse(clean.atLeast)
    }

    @Test
    fun `steps give a daily mean and a best day over the days that have steps only`() {
        val r = Random(13)
        fun d(i: Int, steps: Long?) = day(today.minusDays(i.toLong()).toString(), listOf(trip(i * 1_000_000L + 1, "walk", null, samplesFor("walk", r, 10))), steps)
        val s = StatsCalc.period(listOf(d(0, 8000), d(1, null), d(2, 4000), d(3, 0)), today, 7, 95, 5)
        assertEquals(6000L, s.stepsMeanPerDay) // the day without steps and the day with 0 do not count as 0
        assertEquals(8000L, s.stepsBestDay)
        val none = StatsCalc.period(listOf(d(0, null)), today, 7, 95, 5)
        assertNull(none.stepsMeanPerDay); assertNull(none.stepsBestDay)
    }

    @Test
    fun `an empty store shows nothing`() {
        val s = StatsCalc.period(emptyList(), today, null, 95, 5)
        assertTrue(s.isEmpty)
        assertEquals(0, s.modes.size)
        assertNull(DayText.statsLimits(s))
    }

    @Test
    fun `speeds above 150 land in the last bin and never break the merge`() {
        val h = HashMap<Int, Long>()
        Hist.add(h, 400.0, 10); Hist.add(h, 5.0, 100)
        val hs = Hist.sorted(h)
        assertEquals(150, hs.last().first)
        assertEquals(5.5, Hist.percentile(hs, 0.5), 0.6)
    }
}
