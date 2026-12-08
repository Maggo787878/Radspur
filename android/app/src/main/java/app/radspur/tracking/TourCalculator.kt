package app.radspur.tracking

import kotlin.math.*

/** Ein GPS-Messpunkt, unabhängig von Android (für Tests und Nachberechnung). */
data class Fix(
    val time: Long,           // ms
    val lat: Double,
    val lon: Double,
    val alt: Double? = null,
    val acc: Float? = null,   // horizontale Genauigkeit in m (68 %)
    val speed: Float? = null, // Doppler-Geschwindigkeit des GPS-Chips in m/s
    val speedAcc: Float? = null,
)

fun haversine(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(bLat - aLat)
    val dLon = Math.toRadians(bLon - aLon)
    val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * sin(dLon / 2).pow(2)
    return 2 * r * asin(sqrt(h))
}

/**
 * Laufende Tour-Statistik aus GPS-Messpunkten.
 *
 * GPS ist verrauscht – besonders im Wald, zwischen Häusern oder wenn Android ersatzweise
 * WLAN-/Mobilfunk-Positionen liefert. Damit daraus weder Zickzack-Strecke noch absurde
 * Höchstgeschwindigkeiten werden:
 *  - Punkte mit mehr als [MAX_ACCURACY_M] Ungenauigkeit werden verworfen.
 *  - Sprünge (physikalisch unmögliche Geschwindigkeit, oder viel schneller als der
 *    GPS-Chip selbst misst) werden verworfen. Folgen mehrere solcher Punkte, war
 *    vermutlich der vorige falsch – dann gilt der neue Ort, ohne Strecke zu zählen.
 *  - Strecke zählt erst, wenn sich die Position deutlich (mind. [MIN_STEP_M] bzw. das
 *    [STEP_ACC_FACTOR]-fache der Ungenauigkeit) vom letzten gezählten Punkt entfernt hat.
 *    Rauschen verlängert jedes Teilstück um etwa σ²/Länge – längere Teilstücke halten
 *    den Fehler klein.
 *  - Die Höchstgeschwindigkeit stammt nur aus der Doppler-Messung, als Median über
 *    [SPEED_WINDOW] Werte – ein einzelner Ausreißer zählt nicht.
 *  - Höhenmeter mit [ELEV_HYSTERESIS_M] Hysterese.
 */
class TourCalculator(
    var distanceM: Double = 0.0,
    var movingS: Long = 0,
    var maxSpeed: Double = 0.0,
    var elevGain: Double = 0.0,
    /** Plausibilitätsgrenze in m/s (Rad 25 = 90 km/h, Laufen 8,5 ≈ 30 km/h). */
    private val maxPlausibleSpeed: Double = MAX_SPEED_BIKE,
    private val minStep: Double = MIN_STEP_M,
    private val stepAccFactor: Double = STEP_ACC_FACTOR,
) {
    private var anchor: Fix? = null    // letzter Punkt, bis zu dem Strecke gezählt wurde
    private var last: Fix? = null      // letzter akzeptierter Punkt (für Zeit und Sprungprüfung)
    private var rejectedInRow = 0
    private var refAlt: Double? = null
    private val speeds = ArrayDeque<Double>()
    private val recent = ArrayDeque<Double>()            // Geschwindigkeit aus Positionen (Sprungprüfung ohne Doppler)
    private val window = ArrayDeque<Pair<Long, Double>>() // Zeit → kumulierte Strecke (Max ohne Doppler)
    private var cum = 0.0
    private var hasDoppler = false

    /** Liefert true, wenn der Punkt als Streckenpunkt gespeichert werden soll. */
    fun add(f: Fix): Boolean {
        val acc = f.acc ?: DEFAULT_ACCURACY_M // GPX-Dateien enthalten keine Genauigkeit
        if (acc > MAX_ACCURACY_M) return false
        val prev = last
        if (prev == null) {
            start(f)
            return true
        }
        val dt = (f.time - prev.time) / 1000.0
        if (dt <= 0) return false

        val d = haversine(prev.lat, prev.lon, f.lat, f.lon)
        val implied = d / dt
        val doppler = f.speed?.toDouble()
        var jump = implied > maxPlausibleSpeed ||
            (doppler != null && d > JUMP_MIN_M && implied > doppler * 2 + 4)
        // Ohne Doppler (GPX): mit der zuletzt aus Positionen gemessenen Geschwindigkeit vergleichen
        if (!jump && doppler == null && recent.size >= 3 && d > JUMP_MIN_M) {
            jump = implied > recent.sorted()[recent.size / 2] * 2 + 4
        }
        if (jump) {
            if (++rejectedInRow < JUMP_RESET_AFTER) return false
            // Mehrere „Sprünge“ in Folge: der neue Ort ist echt (z. B. nach Tunnel). Neu ansetzen.
            start(f, keepStats = true)
            return true
        }
        rejectedInRow = 0
        recent.addLast(implied)
        if (recent.size > SPEED_WINDOW) recent.removeFirst()

        // Zeit in Bewegung
        val speedNow = doppler ?: implied
        if (speedNow >= MIN_MOVING_SPEED && dt <= MAX_GAP_S) movingS += dt.roundToLong().coerceAtLeast(1)

        // Höchstgeschwindigkeit: Median der letzten Doppler-Werte; ohne Doppler (GPX) über ≥ 10 s gemittelt
        if (doppler == null && !hasDoppler) {
            cum += d
            window.addLast(f.time to cum)
            while (window.size > 1 && f.time - window.elementAt(1).first >= 10_000) window.removeFirst()
            val (t0, c0) = window.first()
            val span = (f.time - t0) / 1000.0
            if (span >= 10) {
                val v = (cum - c0) / span
                if (v <= maxPlausibleSpeed) maxSpeed = max(maxSpeed, v)
            }
        }
        if (doppler != null) hasDoppler = true
        if (doppler != null && (f.speedAcc == null || f.speedAcc <= MAX_SPEED_ACC)) {
            speeds.addLast(doppler)
            if (speeds.size > SPEED_WINDOW) speeds.removeFirst()
            if (speeds.size == SPEED_WINDOW) {
                val median = speeds.sorted()[SPEED_WINDOW / 2]
                if (median <= maxPlausibleSpeed) maxSpeed = max(maxSpeed, median)
            }
        }

        // Höhenmeter
        f.alt?.let { alt ->
            val ref = refAlt
            when {
                ref == null -> refAlt = alt
                alt - ref > ELEV_HYSTERESIS_M -> { elevGain += alt - ref; refAlt = alt }
                ref - alt > ELEV_HYSTERESIS_M -> refAlt = alt
            }
        }
        last = f

        // Strecke: erst zählen, wenn die Bewegung deutlich größer als die Messungenauigkeit ist
        val a = anchor!!
        val fromAnchor = haversine(a.lat, a.lon, f.lat, f.lon)
        val threshold = max(minStep, max(acc.toDouble(), a.acc?.toDouble() ?: acc.toDouble()) * stepAccFactor)
        if (fromAnchor >= threshold) {
            distanceM += fromAnchor
            anchor = f
            return true
        }
        return false
    }

    private fun start(f: Fix, keepStats: Boolean = true) {
        anchor = f
        last = f
        rejectedInRow = 0
        speeds.clear(); recent.clear(); window.clear()
        if (!keepStats) { distanceM = 0.0; movingS = 0; maxSpeed = 0.0; elevGain = 0.0 }
        f.alt?.let { refAlt = it }
    }

    /** Nach einer Pause beginnt ein neuer Abschnitt ohne Distanzsprung. */
    fun resetSegment() {
        anchor = null; last = null; rejectedInRow = 0; speeds.clear(); recent.clear(); window.clear()
    }

    companion object {
        const val MAX_ACCURACY_M = 20f
        const val DEFAULT_ACCURACY_M = 5f      // für Punkte ohne Angabe (GPX), wie am Server
        const val MIN_MOVING_SPEED = 0.8       // m/s ≈ 3 km/h
        const val MAX_GAP_S = 15.0
        const val MAX_SPEED_BIKE = 25.0        // m/s = 90 km/h
        const val MAX_SPEED_RUN = 8.5          // m/s ≈ 30 km/h
        const val MAX_SPEED_ZWIFT = 30.0       // m/s = 108 km/h (virtuelle Abfahrten)
        const val JUMP_MIN_M = 15.0            // kleinere Abweichungen sind normales Rauschen
        const val JUMP_RESET_AFTER = 5
        // Versuchsreihe mit 20 simulierten Fahrten (TourCalculatorTest): Fehler +0,9…+1,7 %
        const val MIN_STEP_M = 20.0
        const val STEP_ACC_FACTOR = 3.5
        const val SPEED_WINDOW = 5
        const val MAX_SPEED_ACC = 2.0f         // m/s, Doppler-Genauigkeit (falls vom Gerät gemeldet)
        const val ELEV_HYSTERESIS_M = 5.0

        fun forSport(sport: app.radspur.data.Sport, d: Double = 0.0, m: Long = 0, max: Double = 0.0, e: Double = 0.0) =
            TourCalculator(d, m, max, e, when (sport) {
                app.radspur.data.Sport.RUN -> MAX_SPEED_RUN
                app.radspur.data.Sport.ZWIFT -> MAX_SPEED_ZWIFT
                app.radspur.data.Sport.BIKE -> MAX_SPEED_BIKE
            })
    }
}
