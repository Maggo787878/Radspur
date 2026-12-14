package app.radspur.tracking

import app.radspur.net.PlannedRoute
import app.radspur.net.RouteTurn
import kotlin.math.*

/** Was die Aufzeichnung zur geführten Route anzeigt. */
data class GuideState(
    val next: RouteTurn? = null,     // nächste Abbiegung
    val distToNext: Double = 0.0,    // Meter bis dorthin (entlang der Route)
    val remaining: Double = 0.0,     // Meter bis zum Ziel
    val offRoute: Boolean = false,
    val arrived: Boolean = false,
    val started: Boolean = true,     // false: noch nicht an der Route (zum Start fahren)
)

/**
 * Verfolgt die Position entlang einer geplanten Route und liefert Ansagen:
 * „In 200 Metern rechts abbiegen“, „Jetzt rechts abbiegen“, „Route verlassen“, „Ziel erreicht“.
 * Reine Logik ohne Android – im Test mit simulierten GPS-Punkten prüfbar.
 */
class RouteGuide(private val route: PlannedRoute, run: Boolean = false) {
    private val pts = route.track
    private val cum = DoubleArray(pts.size)
    private val cues = route.cues
    private val farM = if (run) 80.0 else 200.0   // Vorankündigung
    private val nearM = if (run) 20.0 else 35.0   // „Jetzt …“
    private var idx = 0                            // Segment, auf dem man zuletzt war
    private var s = 0.0                            // Meter entlang der Route
    private var located = false
    private var offCount = 0
    private var onCount = 0
    private var off = false
    private var arrived = false
    private val farDone = HashSet<Int>()
    private val nearDone = HashSet<Int>()

    val total get() = cum.lastOrNull() ?: 0.0

    init {
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + dist(pts[i - 1], pts[i])
    }

    /** Neue GPS-Position; liefert den Anzeigezustand und die jetzt fälligen Ansagen. */
    fun update(lat: Double, lon: Double, accuracy: Float? = null): Pair<GuideState, List<String>> {
        val say = mutableListOf<String>()
        if (pts.size < 2) return GuideState(started = false) to say
        val acc = (accuracy ?: 10f).toDouble().coerceAtMost(30.0)

        // Nächstgelegenen Punkt der Route suchen: erst in der Nähe der bisherigen Stelle (vorwärts),
        // so springt die Führung bei Schleifen und Hin-und-zurück-Strecken nicht ans falsche Ende.
        val limit = 40.0 + acc
        val fromIdx = if (located) max(0, idx - 15) else 0
        // Erst nur kurz voraus suchen (300 m), dann – wenn dort nichts passt (Funkloch, Abkürzung,
        // zurück auf die Route) – die ganze restliche Strecke.
        var best = findNearest(lat, lon, fromIdx, if (located && !off) 300.0 else Double.MAX_VALUE)
        if (best.d > limit) best = findNearest(lat, lon, fromIdx, Double.MAX_VALUE).takeIf { it.d < best.d } ?: best
        if (!located && best.d <= limit) best = earliest(lat, lon, best.d + 15) // Start = Ziel: am Anfang beginnen
        if (best.d > limit) {
            onCount = 0
            if (located && !off && ++offCount >= 3) { off = true; say += "Du hast die Route verlassen" }
        } else {
            offCount = 0
            if (off) {
                if (++onCount >= 2) { off = false; say += "Zurück auf der Route" }
            }
            if (!off) {
                located = true
                idx = best.seg; s = best.s
            }
        }

        val remaining = (total - s).coerceAtLeast(0.0)
        if (located && !off && !arrived && remaining < max(25.0, nearM)) {
            arrived = true; say += "Ziel erreicht"
        }

        val nextI = cues.indexOfFirst { cum[it.index] > s + 3 }
        val next = cues.getOrNull(nextI)
        val dNext = next?.let { cum[it.index] - s } ?: remaining
        if (located && !off && !arrived && next != null) {
            if (dNext <= nearM && nextI !in nearDone) {
                nearDone += nextI; farDone += nextI
                // Abbiegungen kurz danach (< 60 m) gleich mit ansagen: „Jetzt rechts abbiegen, dann links abbiegen“
                val chain = StringBuilder("Jetzt " + lower(next.text))
                var k = nextI
                while (k + 1 < cues.size && cum[cues[k + 1].index] - cum[cues[k].index] < 60) {
                    k++; nearDone += k; farDone += k
                    chain.append(", dann ").append(lower(cues[k].text))
                }
                say += chain.toString()
            } else if (dNext in (nearM + 15)..farM && nextI !in farDone) {
                farDone += nextI
                say += "In ${spoken(dNext)} " + lower(next.text)
            }
        }
        return GuideState(next, dNext, remaining, off, arrived, located) to say
    }

    private data class Hit(val seg: Int, val s: Double, val d: Double)

    /** Erster Abschnitt der Route, der höchstens [maxD] entfernt ist. */
    private fun earliest(lat: Double, lon: Double, maxD: Double): Hit {
        for (i in 0 until pts.size - 1) {
            val (t, d) = project(lat, lon, pts[i], pts[i + 1])
            if (d <= maxD) return Hit(i, cum[i] + t * (cum[i + 1] - cum[i]), d)
        }
        return Hit(0, 0.0, Double.MAX_VALUE)
    }

    /**
     * Nächster Punkt der Route ab Segment [from]. Liegen zwei Stellen gleich nah (Hin- und Rückweg
     * auf derselben Straße), gewinnt die, die näher an der bisherigen Position entlang der Route liegt.
     */
    private fun findNearest(lat: Double, lon: Double, from: Int, aheadMeters: Double): Hit {
        var best = Hit(from, cum[from], Double.MAX_VALUE)
        var bestScore = Double.MAX_VALUE
        val stop = cum[from] + aheadMeters
        var i = from
        while (i < pts.size - 1 && cum[i] <= stop) {
            val (t, d) = project(lat, lon, pts[i], pts[i + 1])
            val sAt = cum[i] + t * (cum[i + 1] - cum[i])
            val score = d + if (located) 0.1 * max(0.0, abs(sAt - s) - 30) else 0.0
            if (score < bestScore) { bestScore = score; best = Hit(i, sAt, d) }
            i++
        }
        return best
    }

    companion object {
        fun lower(t: String) = t.replaceFirstChar { it.lowercase() }
            .replace("im kreisverkehr", "im Kreisverkehr").replace("in den kreisverkehr", "in den Kreisverkehr")

        /** Gesprochene Entfernung, gerundet: „200 Metern“, „1 Kilometer“. */
        fun spoken(m: Double): String = when {
            m >= 950 -> "%.0f Kilometer".format(m / 1000).let { if (it.startsWith("1 ")) "einem Kilometer" else it.replace(" Kilometer", " Kilometern") }
            m >= 100 -> "${(m / 50).roundToInt() * 50} Metern"
            else -> "${max(10, (m / 10).roundToInt() * 10)} Metern"
        }

        /** Anzeige: „200 m“, „1,2 km“. */
        fun shown(m: Double): String = if (m >= 1000) "%.1f km".format(java.util.Locale.GERMAN, m / 1000)
            else "${if (m >= 100) (m / 10).roundToInt() * 10 else m.roundToInt()} m"

        fun dist(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(b.first - a.first)
            val dLon = Math.toRadians(b.second - a.second)
            val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.first)) * cos(Math.toRadians(b.first)) * sin(dLon / 2).pow(2)
            return 2 * r * asin(sqrt(h))
        }

        /** Lot auf die Strecke a–b (lokal flach): Anteil t (0..1) und Abstand in Metern. */
        fun project(lat: Double, lon: Double, a: Pair<Double, Double>, b: Pair<Double, Double>): Pair<Double, Double> {
            val ky = 111_320.0
            val kx = ky * cos(Math.toRadians(a.first))
            val px = (lon - a.second) * kx; val py = (lat - a.first) * ky
            val bx = (b.second - a.second) * kx; val by = (b.first - a.first) * ky
            val l2 = bx * bx + by * by
            val t = if (l2 == 0.0) 0.0 else ((px * bx + py * by) / l2).coerceIn(0.0, 1.0)
            return t to hypot(px - t * bx, py - t * by)
        }
    }
}
