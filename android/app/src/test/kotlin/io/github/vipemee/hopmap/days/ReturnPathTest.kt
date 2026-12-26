package io.github.vipemee.hopmap.days
import io.github.vipemee.hopmap.util.Geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

/** D8-5: the way back, on synthetic coordinates (about 111 km per degree of latitude). */
class ReturnPathTest {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }

    private val lon0 = 5.0
    private val lat0 = 45.0
    private val mPerDeg = 111_320.0
    private val eastPerM = 1.0 / (mPerDeg * Math.cos(Math.toRadians(45.0)))

    private fun fix(t: Long, northM: Double, eastM: Double, gap: String? = null) =
        Fix(t * 1000, lat0 + northM / mPerDeg, lon0 + eastM * eastPerM, 5.0, null, "walking", gap, null)

    /** A straight walk to the north, one point every 10 m. */
    private fun northWalk(n: Int) = (0 until n).map { fix(it.toLong(), it * 10.0, 0.0) }

    private fun pts(f: List<Fix>) = ReturnPath.reverse(f)

    /** Target 0 of a reversed 10 point walk; the phone is [northM] metres north of it. */
    private fun adv(p: List<ReturnPath.P>, northM: Double, acc: Double) =
        ReturnPath.advance(p, 0, p[0].lat + northM / mPerDeg, p[0].lon, acc, 15.0, 0)

    @Test
    fun `reversal puts the last point first and keeps every point`() {
        val w = northWalk(6)
        val r = ReturnPath.reverse(w)
        assertEquals(6, r.size)
        for (i in w.indices) assertEquals(w[w.size - 1 - i].lat, r[i].lat, 0.0)
    }

    @Test
    fun `bearing maths on the four directions and the relative angle`() {
        assertEquals(0.0, ReturnPath.bearingDeg(45.0, 5.0, 45.01, 5.0), 0.01)
        assertEquals(180.0, ReturnPath.bearingDeg(45.0, 5.0, 44.99, 5.0), 0.01)
        assertEquals(90.0, ReturnPath.bearingDeg(45.0, 5.0, 45.0, 5.01), 0.2)
        assertEquals(270.0, ReturnPath.bearingDeg(45.0, 5.0, 45.0, 4.99), 0.2)
        assertEquals(90.0, ReturnPath.relativeDeg(90.0, 0.0), 1e-9) // target east, facing north: turn right
        assertEquals(-90.0, ReturnPath.relativeDeg(270.0, 0.0), 1e-9)
        assertEquals(20.0, ReturnPath.relativeDeg(10.0, 350.0), 1e-9) // across north
        assertEquals(-20.0, ReturnPath.relativeDeg(350.0, 10.0), 1e-9)
        assertEquals(180.0, ReturnPath.relativeDeg(180.0, 0.0), 1e-9)
    }

    @Test
    fun `the target advances inside the radius and never inside less than the accuracy`() {
        val p = pts(northWalk(10)) // starts at 90 m north and comes back south
        assertEquals(0, adv(p, 20.0, 3.0)) // 20 m away, radius 15 m, good fix: no advance
        assertTrue(adv(p, 20.0, 30.0) >= 1) // same place, 30 m accuracy: the radius is never below the accuracy
        assertEquals(1, adv(p, 0.0, 3.0)) // on the point: next one
    }

    @Test
    fun `lookahead jumps over a skipped point and the final point means arrived`() {
        val p = pts(northWalk(10))
        assertEquals(4, ReturnPath.advance(p, 1, p[3].lat, p[3].lon, 3.0, 5.0, 4))
        assertEquals(1, ReturnPath.advance(p, 1, p[3].lat, p[3].lon, 3.0, 5.0, 0))
        val last = p.last()
        val pr = ReturnPath.progress(p, 9, last.lat, last.lon, 3.0, 15.0, 4)
        assertTrue(pr.arrived)
        assertEquals(p.size, pr.next)
        assertEquals(0.0, pr.leftM, 0.0)
    }

    @Test
    fun `distance left is the way to the target plus the rest of the path`() {
        val p = pts(northWalk(10)) // 90 m in total
        val pr = ReturnPath.progress(p, 0, p[0].lat + 30.0 / mPerDeg, p[0].lon, 3.0, 5.0, 0)
        assertEquals(0, pr.next)
        assertEquals(30.0, pr.toNextM, 0.5)
        assertEquals(120.0, pr.leftM, 1.0)
        assertEquals(180.0, pr.bearingDeg!!, 0.5) // the target is south of the position
    }

    @Test
    fun `off path distance is the distance to the closest segment`() {
        val p = pts(northWalk(10))
        val east = ReturnPath.offPathM(p, 3, p[3].lat + 5.0 / mPerDeg, p[3].lon + 40.0 * eastPerM, 3)
        assertEquals(40.0, east, 1.0)
        assertEquals(0.0, ReturnPath.offPathM(p, 3, p[3].lat + 5.0 / mPerDeg, p[3].lon, 3), 0.5)
    }

    @Test
    fun `light simplification keeps the shape`() {
        val l = ArrayList<Fix>()
        var t = 0L
        for (i in 0..30) l.add(fix(t++, i * 10.0, if (i % 2 == 0) 0.0 else 1.0))
        for (i in 1..30) l.add(fix(t++, 300.0, i * 10.0 + (if (i % 2 == 0) 0.0 else 1.0)))
        val full = pts(l)
        val s = ReturnPath.simplify(full, 5.0)
        assertTrue(s.size < full.size / 3)
        assertTrue(s.size >= 3)
        assertEquals(full.first().lat, s.first().lat, 0.0)
        assertEquals(full.last().lon, s.last().lon, 0.0)
        for (q in full) assertTrue(ReturnPath.offPathM(s, 0, q.lat, q.lon, s.size) <= 5.01) // every dropped point stays near the line
        assertTrue(s.any { Geo.distanceM(it.lat, it.lon, lat0 + 300.0 / mPerDeg, lon0) < 3.0 }) // the corner is kept
        assertEquals(full.size, ReturnPath.simplify(full, 0.0).size)
    }

    @Test
    fun `geo uri and the waypoint cap`() {
        assertEquals("geo:45.000000,5.000000?q=45.000000,5.000000", ReturnPath.geoUri(45.0, 5.0))
        val p = pts(northWalk(100))
        val w = ReturnPath.evenWaypoints(p, 9)
        assertEquals(9, w.size)
        val idx = w.map { q -> p.indexOfFirst { it === q } }
        assertTrue(idx.zipWithNext().all { (a, b) -> b > a })
        val steps = (listOf(0) + idx + listOf(p.size - 1)).zipWithNext().map { (a, b) -> b - a }
        assertTrue(steps.max() - steps.min() <= 1)
        assertFalse(idx.contains(0) || idx.contains(p.size - 1))
        assertEquals(2, ReturnPath.evenWaypoints(pts(northWalk(4)), 9).size)
        assertEquals(0, ReturnPath.evenWaypoints(pts(northWalk(2)), 9).size)
        assertEquals(0, ReturnPath.evenWaypoints(p, 0).size)
        val url = ReturnPath.directionsUrl(p, 9)
        assertTrue(url.startsWith("https://"))
        assertEquals(9, url.substringAfter("waypoints=").split("%7C").size)
        assertTrue(url.contains("destination=" + String.format(java.util.Locale.US, "%.6f,%.6f", p.last().lat, p.last().lon)))
    }

    @Test
    fun `reversed GPX is valid, reversed in order, split at gaps, without time`() {
        val f = ArrayList<Fix>()
        for (i in 0 until 5) f.add(fix(i.toLong(), i * 10.0, 0.0))
        for (i in 5 until 10) f.add(fix(i.toLong() + 10000, i * 10.0, 0.0, if (i == 5) "no_fix" else null))
        val xml = ReturnGpx.gpx(f, "the start of Walk 2026-12-11 08:42 & more", 10_800, 0.0)
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(xml.byteInputStream())
        assertEquals("1.1", doc.documentElement.getAttribute("version"))
        assertEquals(1, doc.getElementsByTagNameNS("*", "trk").length)
        assertEquals("Back to the start of Walk 2026-12-11 08:42 & more", doc.getElementsByTagNameNS("*", "name").item(0).textContent)
        assertEquals(2, doc.getElementsByTagNameNS("*", "trkseg").length)
        assertEquals(0, doc.getElementsByTagNameNS("*", "time").length)
        assertEquals(10, doc.getElementsByTagNameNS("*", "trkpt").length)
        val firstPt = doc.getElementsByTagNameNS("*", "trkpt").item(0)
        assertEquals(f.last().lat, firstPt.attributes.getNamedItem("lat").nodeValue.toDouble(), 1e-6) // last point of the walk first
        val lastPt = doc.getElementsByTagNameNS("*", "trkpt").item(9)
        assertEquals(f.first().lat, lastPt.attributes.getNamedItem("lat").nodeValue.toDouble(), 1e-6)
    }

    @Test
    fun `simplified GPX keeps the end points`() {
        val f = (0 until 50).map { fix(it.toLong(), it * 10.0, if (it % 2 == 0) 0.0 else 1.0) }
        val segs = ReturnGpx.reversedSegments(f, 10_800, 5.0)
        assertEquals(1, segs.size)
        assertTrue(segs[0].size in 2..5)
        assertTrue(abs(segs[0].first().lat - f.last().lat) < 1e-12)
        assertTrue(abs(segs[0].last().lat - f.first().lat) < 1e-12)
    }
}
