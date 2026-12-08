package app.radspur.export

import app.radspur.data.Sport
import app.radspur.data.Tour
import app.radspur.ui.ManualInput
import app.radspur.ui.toTour
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class GpxImportTest {
    // Gleiche Datei wie server/zwift_test.go (fixedGPX)
    private val fixedGpx = """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="Zwift" xmlns="http://www.topografix.com/GPX/1/1">
<trk><name>Zwift - Watopia</name><type>VirtualRide</type><trkseg>
<trkpt lat="-11.6400000" lon="166.9500000"><ele>10.0</ele><time>2026-12-01T17:00:00Z</time></trkpt>
<trkpt lat="-11.6390000" lon="166.9500000"><ele>12.0</ele><time>2026-12-01T17:00:10Z</time></trkpt>
<trkpt lat="-11.6380000" lon="166.9500000"><ele>15.0</ele><time>2026-12-01T17:00:20Z</time></trkpt>
<trkpt lat="-11.6370000" lon="166.9500000"><ele>19.0</ele><time>2026-12-01T17:00:30Z</time></trkpt>
</trkseg></trk></gpx>"""

    @Test fun sameIdAsServer() {
        val r = GpxImporter.read(fixedGpx.byteInputStream())
        assertEquals("gpx-f794cef8855e6b133d142133", r.tour.clientId) // vom Go-Test berechnet
        assertEquals(Sport.ZWIFT, r.detectedSport)
        assertEquals("zwift", r.tour.type)
        assertEquals(Tour.SOURCE_GPX, r.tour.source)
        assertEquals("Zwift - Watopia", r.tour.name)
        assertEquals(4, r.points.size)
        assertEquals(30, (r.tour.endTs - r.tour.startTs) / 1000)
        assertEquals(333.0, r.tour.distanceM, 25.0) // 3 × 111 m, Mindestabstand 20 m
    }

    @Test fun overridesAndTimeFormats() {
        val gpx = fixedGpx.replace("2026-12-01T17:00:00Z", "2026-12-01T18:00:00.000+01:00")
        val r = GpxImporter.read(gpx.byteInputStream(), Sport.BIKE, "Abendrunde")
        assertEquals(Sport.BIKE.id, r.tour.type)
        assertEquals("Abendrunde", r.tour.name)
        assertEquals(GpxImporter.parseTime("2026-12-01T17:00:00Z"), r.tour.startTs) // +01:00 korrekt umgerechnet
    }

    @Test fun detectsSports() {
        assertEquals(Sport.ZWIFT, GpxImporter.detectSport("virtualride", "stravagpx", "Morning Ride"))
        assertEquals(Sport.ZWIFT, GpxImporter.detectSport("cycling", "", "Zwift - Watopia"))
        assertEquals(Sport.RUN, GpxImporter.detectSport("running", "garmin", ""))
        assertEquals(Sport.BIKE, GpxImporter.detectSport("cycling", "garmin edge 840", ""))
    }

    @Test fun rejectsBadFiles() {
        val noTime = fixedGpx.replace(Regex("<time>[^<]*</time>"), "")
        assertTrue(runCatching { GpxImporter.read(noTime.byteInputStream()) }.exceptionOrNull()!!.message!!.contains("Zeitstempel"))
        assertTrue(runCatching { GpxImporter.read("kein xml <<<".byteInputStream()) }.exceptionOrNull() is GpxImportException)
        val xxe = """<?xml version="1.0"?><!DOCTYPE gpx [<!ENTITY x SYSTEM "file:///etc/passwd">]><gpx><trk><name>&x;</name></trk></gpx>"""
        assertTrue(runCatching { GpxImporter.read(xxe.byteInputStream()) }.exceptionOrNull() is GpxImportException)
    }

    @Test fun manualInputValidation() {
        val zone = ZoneId.of("Europe/Vienna")
        val ok = ManualInput("Zwift Rennen", Sport.ZWIFT, LocalDate.of(2026, 12, 1), LocalTime.of(18, 30), "32,5", "1", "05", "450")
        val t = ok.toTour(zone, now = 1_800_000_000_000).getOrThrow()
        assertEquals(32500.0, t.distanceM, 0.0)
        assertEquals(3900, t.movingS)
        assertEquals(Tour.SOURCE_MANUAL, t.source)
        assertEquals("zwift", t.type)
        assertEquals(t.startTs + 3_900_000, t.endTs)
        assertTrue(t.clientId.startsWith("manual-"))
        fun err(m: ManualInput) = m.toTour(zone, now = 1_800_000_000_000).exceptionOrNull()?.message ?: ""
        assertTrue(err(ok.copy(km = "")).contains("Distanz"))
        assertTrue(err(ok.copy(hours = "0", minutes = "0")).contains("Zeit"))
        assertTrue(err(ok.copy(km = "200", hours = "0", minutes = "30")).contains("108 km/h"))
        assertTrue(err(ok.copy(date = LocalDate.of(2027, 12, 1))).contains("Zukunft"))
        assertEquals("Zwift 01.12.2026 18:30", ok.copy(name = "").toTour(zone, 1_800_000_000_000).getOrThrow().name)
    }
}
