package app.radspur.tracking

import app.radspur.data.Sport
import app.radspur.data.Tour
import app.radspur.data.TrackPoint
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.*
import kotlin.random.Random

/**
 * Simulierte Fahrten mit realistischem GPS-Verhalten: Rauschen, Wald mit schlechtem Empfang,
 * Sprünge auf WLAN-/Mobilfunkpositionen, einzelner Doppler-Ausreißer, Ampelstopp.
 */
class TourCalculatorTest {

    private data class Sim(val fixes: List<Fix>, val trueDistance: Double, val trueMoving: Long, val trueMax: Double)

    private fun simulateRide(seed: Int = 42): Sim {
        val rnd = Random(seed)
        fun gauss() = sqrt(-2 * ln(rnd.nextDouble().coerceAtLeast(1e-12))) * cos(2 * PI * rnd.nextDouble())
        val fixes = ArrayList<Fix>()
        var lat = 47.80; var lon = 13.04; var heading = 0.6; var t = 0L
        var dist = 0.0; var moving = 0L; var trueMax = 0.0
        var alt = 420.0
        // Abschnitte: (Sekunden, Geschwindigkeit m/s, GPS-Rauschen σ in m, Genauigkeit)
        val segments = listOf(
            Triple(900, 7.0, 4.0), Triple(600, 6.5, 10.0), // Wald: schlechter Empfang
            Triple(180, 0.0, 3.0),                          // Ampel / Pause
            Triple(1200, 7.5, 4.0), Triple(60, 18.0, 3.0),  // Abfahrt mit 65 km/h
            Triple(600, 6.0, 5.0),
        )
        var i = 0
        val jumpAt = setOf(150, 420, 700, 760, 1100, 1350, 1500, 1700)   // Fix-Indizes mit Positionssprung
        val dopplerSpikeAt = 1250
        for ((secs, v, sigma) in segments) {
            for (s in 0 until secs step 2) {
                heading += 0.02 * gauss()
                val step = v * 2
                lat += step * cos(heading) / 111_320
                lon += step * sin(heading) / (111_320 * cos(Math.toRadians(lat)))
                dist += step; if (v > 0) moving += 2; trueMax = max(trueMax, v)
                alt += if (v > 15) -3.0 else 0.15 * gauss()
                var nLat = lat + sigma * gauss() / 111_320
                var nLon = lon + sigma * gauss() / (111_320 * cos(Math.toRadians(lat)))
                var acc = (sigma * 1.6 + rnd.nextDouble() * 3).toFloat()
                var speed: Float? = (v + 0.3 * gauss()).coerceAtLeast(0.0).toFloat()
                if (i in jumpAt) { // Ersatzposition aus WLAN/Mobilfunk, 40–120 m daneben
                    val off = 40 + rnd.nextDouble() * 80; val dir = rnd.nextDouble() * 2 * PI
                    nLat += off * cos(dir) / 111_320; nLon += off * sin(dir) / (111_320 * cos(Math.toRadians(lat)))
                    acc = 18f + rnd.nextFloat() * 2; if (i % 2 == 0) speed = null
                }
                if (i == dopplerSpikeAt) speed = 22.2f   // einzelner Doppler-Ausreißer: 80 km/h
                fixes += Fix(t, nLat, nLon, alt + 3 * gauss(), acc, speed)
                t += 2000; i++
            }
        }
        return Sim(fixes, dist, moving, trueMax)
    }

    /** Die bisherige Berechnung (Version ≤ 0.4) zum Vergleich. */
    private fun oldAlgorithm(fixes: List<Fix>): Pair<Double, Double> {
        var last: Fix? = null; var d = 0.0; var max = 0.0
        for (f in fixes) {
            val acc = f.acc ?: continue
            if (acc > 30f) continue
            val p = last ?: run { last = f; null } ?: continue
            val dt = (f.time - p.time) / 1000.0; if (dt <= 0) continue
            val step = haversine(p.lat, p.lon, f.lat, f.lon)
            val speed = f.speed?.toDouble() ?: (step / dt)
            val moving = speed >= 0.8 && step >= min(acc.toDouble(), 8.0) * 0.5
            if (!moving && step < 3.0) continue
            if (moving) { d += step; if (acc <= 20 && speed in 0.0..25.0) max = max(max, speed) }
            last = f
        }
        return d to max
    }

    @Test fun noisyRideIsMeasuredCorrectly() {
        val sim = simulateRide()
        val calc = TourCalculator.forSport(Sport.BIKE)
        sim.fixes.forEach { calc.add(it) }
        val (oldDist, oldMax) = oldAlgorithm(sim.fixes)
        val errNew = (calc.distanceM - sim.trueDistance) / sim.trueDistance * 100
        val errOld = (oldDist - sim.trueDistance) / sim.trueDistance * 100
        println("Wahr:  %.2f km, max %.1f km/h, Bewegung %d min".format(sim.trueDistance / 1000, sim.trueMax * 3.6, sim.trueMoving / 60))
        println("Alt:   %.2f km (%+.1f %%), max %.1f km/h".format(oldDist / 1000, errOld, oldMax * 3.6))
        println("Neu:   %.2f km (%+.1f %%), max %.1f km/h, Bewegung %d min".format(calc.distanceM / 1000, errNew, calc.maxSpeed * 3.6, calc.movingS / 60))

        // Der Test bildet das gemeldete Problem nach: die alte Berechnung war deutlich zu lang und zu schnell.
        assertTrue("Simulation zu harmlos: alt %.1f %%".format(errOld), errOld > 8)
        assertTrue("Simulation zu harmlos: alt max %.0f km/h".format(oldMax * 3.6), oldMax * 3.6 > 75)
        // Neu: Distanz auf ±3 %, Höchstgeschwindigkeit = echte Abfahrt (65 km/h), kein 80er-Ausreißer
        assertTrue("Distanz %.1f %%".format(errNew), abs(errNew) < 3)
        assertTrue("max %.1f km/h".format(calc.maxSpeed * 3.6), calc.maxSpeed * 3.6 in 60.0..70.0)
        val movErr = abs(calc.movingS - sim.trueMoving).toDouble() / sim.trueMoving
        assertTrue("Bewegungszeit %d s statt %d s".format(calc.movingS, sim.trueMoving), movErr < 0.05)
    }

    @Test fun robustAcrossManySeeds() {
        for (seed in 1..20) {
            val sim = simulateRide(seed)
            val calc = TourCalculator.forSport(Sport.BIKE)
            sim.fixes.forEach { calc.add(it) }
            val err = (calc.distanceM - sim.trueDistance) / sim.trueDistance * 100
            assertTrue("Seed $seed: Distanz %+.1f %%".format(err), abs(err) < 3)
            assertTrue("Seed $seed: max %.0f km/h".format(calc.maxSpeed * 3.6), calc.maxSpeed * 3.6 < 72)
        }
    }

    @Test fun badFirstFixIsReplaced() {
        // Erster Punkt ist eine 300 m daneben liegende Netzwerkposition, danach sauberes GPS.
        val calc = TourCalculator.forSport(Sport.BIKE)
        calc.add(Fix(0, 47.8027, 13.04, acc = 19f))
        var lat = 47.80
        for (i in 1..300) { lat += 14.0 / 111_320; calc.add(Fix(i * 2000L, lat, 13.04, acc = 5f, speed = 7f)) }
        val truth = 299 * 14.0
        assertTrue("Distanz %.0f m statt ~%.0f m".format(calc.distanceM, truth), abs(calc.distanceM - truth) < 120)
    }

    @Test fun runnerSpeedCappedAndPaused() {
        val calc = TourCalculator.forSport(Sport.RUN)
        var lat = 47.80
        for (i in 0..300) {
            lat += 6.0 / 111_320
            val spike = if (i == 100) 12f else 3f      // 43 km/h-Ausreißer beim Laufen
            calc.add(Fix(i * 2000L, lat, 13.04, acc = 6f, speed = spike))
            if (i == 150) { calc.resetSegment(); lat += 500.0 / 111_320 } // Pause, danach woanders weiter
        }
        assertTrue("max %.1f km/h".format(calc.maxSpeed * 3.6), calc.maxSpeed * 3.6 < 12)
        assertTrue("Distanz %.0f m (Pausen-Sprung darf nicht zählen)".format(calc.distanceM), abs(calc.distanceM - 299 * 6.0) < 40)
    }

    @Test fun recalcCleansStoredTour() {
        val sim = simulateRide(7)
        val tour = Tour(1, "c", "Alt", 0, 1, distanceM = 99_999.0, maxSpeed = 22.2)
        val pts = sim.fixes.mapIndexed { i, f -> TrackPoint(i.toLong(), 1, f.time, f.lat, f.lon, f.alt, f.speed, f.acc) }
        val (nt, kept) = TourRecalc.recalc(tour, pts)
        assertTrue(TourRecalc.changed(tour, nt))
        assertTrue("Distanz %.0f".format(nt.distanceM), abs(nt.distanceM - sim.trueDistance) / sim.trueDistance < 0.04)
        assertTrue("bereinigte Punkte %d von %d".format(kept.size, pts.size), kept.size in 200 until pts.size)
    }
}
