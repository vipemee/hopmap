package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import javax.xml.parsers.DocumentBuilderFactory

/** D4: GPX export on synthetic trips. */
class GpxTest {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }

    private val utc: ZoneId = ZoneId.of("UTC")
    private val p = DayParams()

    private fun build(f: List<Fix>) = DayBuilder.build(f, p, utc, PlaceTable(emptyList(), p.stayRadiusM), java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), emptyMap(), emptyMap())
    // ---------------------------------------------------------------- D4 GPX

    private fun parseXml(xml: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(xml.byteInputStream())

    @Test
    fun `GPX is valid 1_1, one track per trip, one segment per continuous part, time ordered`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10)
        s.move(5, 40.0, "vehicle")
        s.gap(10, "no_fix", metres = 5000.0)
        s.add("vehicle")
        s.move(5, 40.0, "vehicle")
        s.still(10)
        val trip = build(s.fixes)["2026-12-10"]!!.trips.single()
        val pts = s.fixes.filter { it.t in trip.start..trip.end }
        val segs = GpxWriter.segments(pts, p.hardGapS)
        assertEquals(2, segs.size) // the gap splits the segment: points are never joined across it
        val xml = GpxWriter.write(listOf(GpxWriter.Track(GpxWriter.trackName("Vehicle", trip.start, utc), segs)))
        val doc = parseXml(xml)
        assertEquals("gpx", doc.documentElement.localName)
        assertEquals("1.1", doc.documentElement.getAttribute("version"))
        assertEquals("http://www.topografix.com/GPX/1/1", doc.documentElement.namespaceURI)
        assertEquals(1, doc.getElementsByTagNameNS("*", "trk").length)
        assertEquals(2, doc.getElementsByTagNameNS("*", "trkseg").length)
        assertEquals(pts.size, doc.getElementsByTagNameNS("*", "trkpt").length)
        assertEquals("Vehicle 2026-12-10 08:10", doc.getElementsByTagNameNS("*", "name").item(0).textContent)
        val times = (0 until doc.getElementsByTagNameNS("*", "time").length).map { java.time.Instant.parse(doc.getElementsByTagNameNS("*", "time").item(it).textContent) }
        assertEquals(times.sorted(), times)
        assertEquals(0, doc.getElementsByTagNameNS("*", "ele").length) // no altitude: no <ele>
        assertFalse(xml.contains("accuracy") || xml.contains("movement")) // no extension, nothing else
        val first = doc.getElementsByTagNameNS("*", "trkpt").item(0)
        assertEquals(6, first.attributes.getNamedItem("lat").nodeValue.substringAfter('.').length) // 6 decimals
        assertTrue(xml.contains("Z</time>")) // UTC
    }

    @Test
    fun `GPX elevation only when present, names are escaped, a trip without points gives no track`() {
        val f = listOf(Fix(1_000_000L, 10.0, -30.0, 5.0, 123.456, "walking", null, null), Fix(1_060_000L, 10.0001, -30.0, 5.0, null, "walking", null, null))
        val xml = GpxWriter.write(listOf(GpxWriter.Track("A & B <x>", listOf(f)), GpxWriter.Track("empty", listOf(emptyList()))))
        val doc = parseXml(xml)
        assertEquals(1, doc.getElementsByTagNameNS("*", "trk").length)
        assertEquals(1, doc.getElementsByTagNameNS("*", "ele").length)
        assertEquals("123.5", doc.getElementsByTagNameNS("*", "ele").item(0).textContent)
        assertEquals("A & B <x>", doc.getElementsByTagNameNS("*", "name").item(0).textContent)
    }

    @Test
    fun `GPX of a whole day has one track per trip in order`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10); s.move(5, 40.0, "vehicle"); s.still(30); s.move(10, 5.0, "walking"); s.still(10)
        val day = build(s.fixes)["2026-12-10"]!!
        val tracks = day.trips.map { t ->
            GpxWriter.Track(GpxWriter.trackName(DayText.modeLabel(t.mode), t.start, utc), GpxWriter.segments(s.fixes.filter { it.t in t.start..t.end }, p.hardGapS))
        }
        val doc = parseXml(GpxWriter.write(tracks))
        assertEquals(2, doc.getElementsByTagNameNS("*", "trk").length)
        val names = (0 until 2).map { doc.getElementsByTagNameNS("*", "name").item(it).textContent }
        assertTrue(names[0].startsWith("Vehicle") && names[1].startsWith("Walk"))
    }

}
