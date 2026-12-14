package app.radspur.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.radspur.data.Sport
import app.radspur.data.Tour
import app.radspur.tracking.LiveTrack
import app.radspur.tracking.TrackStatus
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Rendert die Bildschirme ohne Gerät; kleines Gerät mit 130 % Schrift deckt Platzprobleme auf. */
abstract class ScreensTestBase(device: DeviceConfig) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = device, showSystemUi = false)

    private val mapStub: @Composable (Modifier) -> Unit = { Box(it.background(Color(0xFFD7E3D0))) }
    private fun shot(content: @Composable () -> Unit) =
        paparazzi.snapshot { MaterialTheme { Surface { content() } } }

    private val zone = ZoneId.systemDefault()
    private fun ts(d: LocalDateTime) = d.atZone(zone).toInstant().toEpochMilli()
    private val bike = Tour(
        1, "a", "Radtour Di. 24.11.2026 15:04", ts(LocalDateTime.of(2026, 11, 24, 15, 4)), ts(LocalDateTime.of(2026, 11, 24, 17, 41)),
        distanceM = 48_730.0, movingS = 8_160, maxSpeed = 13.2, elevGain = 412.0, uploaded = true,
    )
    private val run = Tour(
        2, "b", "Lauf So. 22.11.2026 08:12", ts(LocalDateTime.of(2026, 11, 22, 8, 12)), ts(LocalDateTime.of(2026, 11, 22, 9, 1)),
        distanceM = 9_850.0, movingS = 2_890, maxSpeed = 4.4, elevGain = 64.0, type = Sport.RUN.id,
    )
    private val tours = buildList {
        add(bike); add(run)
        var i = 3L
        for (w in 1..20) {
            val d = LocalDateTime.of(2026, 11, 20, 9, 0).minusWeeks(w.toLong())
            add(bike.copy(id = i++, clientId = "w$w", startTs = ts(d), endTs = ts(d.plusHours(2)), distanceM = 15_000.0 + (w * 7919 % 50) * 1000))
        }
    }

    @Test fun recordIdle() = shot {
        RecordContent(LiveTrack(), Sport.BIKE, {}, false, {}, {}, {}, {}, mapStub)
    }

    @Test fun recordBike() = shot {
        RecordContent(
            LiveTrack(TrackStatus.RECORDING, Sport.BIKE, 1, 0, 23_480.0, 3_725, 12.9, 214.0, speed = 7.8, accuracy = 4f),
            Sport.BIKE, {}, false, {}, {}, {}, {}, mapStub,
        )
    }

    @Test fun recordRun() = shot {
        RecordContent(
            LiveTrack(TrackStatus.PAUSED, Sport.RUN, 1, 0, 7_310.0, 2_290, 4.6, 51.0, speed = 3.1, accuracy = 6f),
            Sport.RUN, {}, false, {}, {}, {}, {}, mapStub,
        )
    }

    @Test fun tourList() = shot { TourListContent(tours, null, {}, {}, {}) }

    @Test fun tourDetail() = shot { TourDetailContent(bike, 2_874, true, {}, {}, {}, mapStub) }

    @Test fun tourDetailRun() = shot { TourDetailContent(run, 1_120, true, {}, {}, {}, mapStub) }

    @Test fun stats() = shot { StatsContent(tours, null, {}, LocalDate.of(2026, 11, 24), {}) }

    private val zwift = Tour(
        3, "z", "Zwift Rennen", ts(LocalDateTime.of(2026, 11, 21, 18, 30)), ts(LocalDateTime.of(2026, 11, 21, 19, 35)),
        distanceM = 32_500.0, movingS = 3_900, elevGain = 450.0, type = Sport.ZWIFT.id, source = Tour.SOURCE_MANUAL,
    )

    private val planned = app.radspur.net.PlannedRoute(
        track = List(200) { 47.80 - it * 0.0006 to 13.04 + it * 0.0003 }, distanceM = 16_950.0, ascendM = 25.0, descendM = 6.0,
        timeS = 3_000, turns = List(12) { app.radspur.net.RouteTurn(it * 15 + 2, if (it % 4 == 0) "C" else "TR", "Rechts abbiegen") },
    )

    @Test fun routeEmpty() = shot {
        RouteContent(RouteUi(startText = "Mein Standort"), { ModeTabs(null, {}, {}) }, mapStub)
    }

    @Test fun routeSearch() = shot {
        RouteContent(
            RouteUi(startText = "Mein Standort", destText = "Hallein", hitsFor = RouteField.DEST, hits = listOf(
                app.radspur.net.Place("Hallein, Bezirk Hallein, Salzburg, Österreich", 47.68, 13.09),
                app.radspur.net.Place("Hallein Bahnhof, Bahnhofstraße, Hallein, Salzburg, Österreich", 47.68, 13.1),
            )),
            { ModeTabs(null, {}, {}) }, mapStub,
        )
    }

    @Test fun routePlanned() = shot {
        RouteContent(RouteUi(startText = "Mein Standort", destText = "Hallein", profile = "gravel", route = planned), { ModeTabs(null, {}, {}) }, mapStub)
    }

    private val guided = app.radspur.tracking.GuidedRoute("Nach Hallein", planned, true)
    private val riding = LiveTrack(TrackStatus.RECORDING, Sport.BIKE, 1, 0, 4_230.0, 690, 9.1, 12.0, speed = 6.4, accuracy = 4f)

    @Test fun recordGuided() = shot {
        RecordContent(riding, Sport.BIKE, {}, false, {}, {}, {}, {}, mapStub, guided = guided,
            guide = app.radspur.tracking.GuideState(app.radspur.net.RouteTurn(40, "TR", "Rechts abbiegen"), 180.0, 12_720.0))
    }

    @Test fun recordGuidedRoundabout() = shot {
        RecordContent(riding, Sport.BIKE, {}, false, {}, {}, {}, {}, mapStub, guided = guided.copy(voice = false),
            guide = app.radspur.tracking.GuideState(app.radspur.net.RouteTurn(40, "RNDB", "Im Kreisverkehr 3. Ausfahrt nehmen"), 60.0, 9_100.0))
    }

    @Test fun recordGuidedOffRoute() = shot {
        RecordContent(riding, Sport.BIKE, {}, false, {}, {}, {}, {}, mapStub, guided = guided,
            guide = app.radspur.tracking.GuideState(null, 0.0, 9_100.0, offRoute = true))
    }

    @Test fun tourListWithZwift() = shot { TourListContent(listOf(bike, zwift, run), null, {}, {}, {}) }

    @Test fun tourDetailManual() = shot { TourDetailContent(zwift, 0, true, {}, {}, {}, mapStub) }

    @Test fun addTourManual() = shot {
        AddTourContent(
            0, {}, ManualInput("Zwift Rennen", Sport.ZWIFT, LocalDate.of(2026, 12, 1), java.time.LocalTime.of(18, 30), "32,5", "1", "05", "450"),
            {}, null, {}, {}, {}, null, Sport.BIKE, {}, "", {}, null, false, {}, {},
        )
    }

    @Test fun addTourGpx() = shot {
        val g = app.radspur.export.GpxImport(bike.copy(source = Tour.SOURCE_GPX), List(3_120) { app.radspur.data.TrackPoint(tourId = 0, ts = 0, lat = 0.0, lon = 0.0, alt = null, speed = null, acc = null) }, Sport.BIKE)
        AddTourContent(1, {}, ManualInput(), {}, null, {}, {}, {}, g, Sport.BIKE, {}, "Attersee Runde", {}, null, false, {}, {})
    }
}

class ScreensPixel5Test : ScreensTestBase(DeviceConfig.PIXEL_5)
class ScreensSmallLargeFontTest : ScreensTestBase(DeviceConfig.NEXUS_5.copy(fontScale = 1.3f))
