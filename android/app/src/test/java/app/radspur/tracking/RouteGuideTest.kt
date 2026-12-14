package app.radspur.tracking

import app.radspur.net.PlannedRoute
import app.radspur.net.RouteTurn
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.random.Random

class RouteGuideTest {
    private val lat0 = 47.80
    private val lon0 = 13.00
    private val mLat = 1 / 111_320.0
    private val mLon = 1 / (111_320.0 * cos(Math.toRadians(lat0)))

    /** Punkt x m nach Osten, y m nach Norden. */
    private fun at(x: Double, y: Double) = lat0 + y * mLat to lon0 + x * mLon

    /** Strecke aus Eckpunkten (Meter), alle 10 m ein Punkt; liefert Track und Index jeder Ecke. */
    private fun build(vararg corners: Pair<Double, Double>): Pair<List<Pair<Double, Double>>, List<Int>> {
        val pts = mutableListOf(at(corners[0].first, corners[0].second))
        val idx = mutableListOf<Int>()
        for (k in 1 until corners.size) {
            val (ax, ay) = corners[k - 1]; val (bx, by) = corners[k]
            val len = Math.hypot(bx - ax, by - ay); val n = (len / 10).toInt()
            for (i in 1..n) pts += at(ax + (bx - ax) * i / n, ay + (by - ay) * i / n)
            idx += pts.size - 1
        }
        return pts to idx.dropLast(1)
    }

    /** Fährt die Strecke mit [speed] m/s ab (Punkt alle 2 s, GPS-Rauschen ±[noise] m) und sammelt die Ansagen. */
    private fun ride(
        g: RouteGuide, track: List<Pair<Double, Double>>, speed: Double = 6.0, noise: Double = 5.0, seed: Int = 1,
        detour: (Double) -> Double = { 0.0 },
    ): List<String> {
        val rnd = Random(seed)
        val said = mutableListOf<String>()
        var s = 0.0
        val cum = DoubleArray(track.size).also { for (i in 1 until track.size) it[i] = it[i - 1] + RouteGuide.dist(track[i - 1], track[i]) }
        while (s <= cum.last() + 20) {
            val i = cum.indexOfLast { it <= s }.coerceAtMost(track.size - 2)
            val t = ((s - cum[i]) / (cum[i + 1] - cum[i])).coerceIn(0.0, 1.0)
            val lat = track[i].first + (track[i + 1].first - track[i].first) * t + rnd.nextDouble(-noise, noise) * mLat
            val lon = track[i].second + (track[i + 1].second - track[i].second) * t + (rnd.nextDouble(-noise, noise) + detour(s)) * mLon
            said += g.update(lat, lon, 6f).second
            s += speed * 2
        }
        return said
    }

    private fun route(track: List<Pair<Double, Double>>, turns: List<RouteTurn>) =
        PlannedRoute(track, 0.0, 0.0, 0.0, 0, turns)

    @Test fun announcesEachTurnOnceAndArrival() {
        // 1 km Norden, rechts, 500 m Osten, links, 40 m, links, 300 m
        val (tr, c) = build(0.0 to 0.0, 0.0 to 1000.0, 500.0 to 1000.0, 500.0 to 1040.0, 200.0 to 1040.0)
        val turns = listOf(RouteTurn(c[0], "TR", "Rechts abbiegen"), RouteTurn(c[1], "TL", "Links abbiegen"), RouteTurn(c[2], "TL", "Links abbiegen"))
        for (seed in 1..20) {
            val said = ride(RouteGuide(route(tr, turns)), tr, seed = seed)
            assertEquals("Seed $seed: $said", listOf(
                "In 200 Metern rechts abbiegen", "Jetzt rechts abbiegen",
                "In 200 Metern links abbiegen", "Jetzt links abbiegen, dann links abbiegen",
                "Ziel erreicht",
            ), said)
        }
    }

    @Test fun offRouteAndBack() {
        val (tr, c) = build(0.0 to 0.0, 0.0 to 1500.0, 800.0 to 1500.0)
        val g = RouteGuide(route(tr, listOf(RouteTurn(c[0], "TR", "Rechts abbiegen"))))
        // zwischen 400 und 600 m 120 m neben der Route (Umweg)
        val said = ride(g, tr) { s -> if (s in 400.0..600.0) 120.0 else 0.0 }
        assertEquals(said.toString(), 1, said.count { it == "Du hast die Route verlassen" })
        assertEquals(said.toString(), 1, said.count { it == "Zurück auf der Route" })
        assertTrue(said.indexOf("Zurück auf der Route") < said.indexOf("Jetzt rechts abbiegen"))
        assertEquals("Ziel erreicht", said.last())
    }

    @Test fun outAndBackDoesNotJumpToTheEnd() {
        // 600 m hin, wenden, gleiche Straße zurück: Start und Ziel liegen aufeinander
        val (tr, c) = build(0.0 to 0.0, 0.0 to 600.0, 0.0 to 0.0)
        val g = RouteGuide(route(tr, listOf(RouteTurn(c[0], "TU", "Wenden"))))
        val first = g.update(tr[0].first, tr[0].second, 5f)
        assertFalse("sofort am Ziel", first.first.arrived)
        assertTrue(first.first.remaining > 1100)
        assertEquals(listOf("In 200 Metern wenden", "Jetzt wenden", "Ziel erreicht"), ride(g, tr))
        for (seed in 2..20) {
            val said = ride(RouteGuide(route(tr, listOf(RouteTurn(c[0], "TU", "Wenden")))), tr, seed = seed)
            assertEquals("Seed $seed", listOf("In 200 Metern wenden", "Jetzt wenden", "Ziel erreicht"), said)
        }
    }

    @Test fun approachingFromAwayFirstGuidesToStart() {
        val (tr, c) = build(0.0 to 0.0, 0.0 to 800.0, 400.0 to 800.0)
        val g = RouteGuide(route(tr, listOf(RouteTurn(c[0], "TR", "Rechts abbiegen"))))
        val (st, say) = g.update(at(-300.0, -200.0).first, at(-300.0, -200.0).second, 5f)
        assertFalse(st.started)
        assertTrue("noch nicht auf der Route kein „verlassen“: $say", say.isEmpty())
        repeat(5) { assertTrue(g.update(at(-300.0, -200.0).first, at(-300.0, -200.0).second, 5f).second.isEmpty()) }
    }

    @Test fun runnerGetsShorterLeadDistance() {
        val (tr, c) = build(0.0 to 0.0, 0.0 to 500.0, 300.0 to 500.0)
        val said = ride(RouteGuide(route(tr, listOf(RouteTurn(c[0], "TL", "Links abbiegen"))), run = true), tr, speed = 3.0)
        assertEquals(said.toString(), 3, said.size)
        assertTrue(said[0], Regex("In [5-8]0 Metern links abbiegen").matches(said[0]))
        assertEquals(listOf("Jetzt links abbiegen", "Ziel erreicht"), said.drop(1))
    }

    @Test fun persistsActiveRoute() {
        val (tr, c) = build(0.0 to 0.0, 0.0 to 300.0, 100.0 to 300.0)
        val g = GuidedRoute("Nach Hallein", PlannedRoute(tr, 400.0, 12.0, 3.0, 90, listOf(RouteTurn(c[0], "TR", "Rechts abbiegen"))), false)
        assertEquals(g, ActiveRoute.fromJson(ActiveRoute.toJson(g)))
    }

    /** Echte Route Salzburg → Hallein (aufgezeichnete BRouter-Antwort, 34 Hinweise) mit GPS-Rauschen abfahren. */
    @Test fun realRouteSalzburgHallein() {
        val f = listOf("../server/testdata/brouter_turns.geojson", "../../server/testdata/brouter_turns.geojson").map { java.io.File(it) }.first { it.exists() }
        val feat = org.json.JSONObject(f.readText()).getJSONArray("features").getJSONObject(0)
        val coords = feat.getJSONObject("geometry").getJSONArray("coordinates")
        val track = (0 until coords.length()).map { coords.getJSONArray(it).let { c -> c.getDouble(1) to c.getDouble(0) } }
        val cmds = mapOf(1 to "C", 2 to "TL", 3 to "TSLL", 4 to "TSHL", 5 to "TR", 6 to "TSLR", 7 to "TSHR", 8 to "KL", 9 to "KR", 13 to "RNDB")
        val vh = feat.getJSONObject("properties").getJSONArray("voicehints")
        val turns = (0 until vh.length()).map { vh.getJSONArray(it).let { h -> RouteTurn(h.getInt(0), cmds.getValue(h.getInt(1)), "Abbiegen ${h.getInt(0)}") } }
        val r = route(track, turns)
        for (seed in 1..10) {
            val said = ride(RouteGuide(r), track, speed = 7.0, noise = 8.0, seed = seed)
            assertFalse("Seed $seed: $said", said.any { "verlassen" in it })
            assertEquals("Seed $seed", "Ziel erreicht", said.last())
            // jede angezeigte Abbiegung genau einmal mit „Jetzt“ (einzeln oder als „dann …“)
            val announced = said.filter { it.startsWith("Jetzt") }.flatMap { Regex("abbiegen (\\d+)").findAll(it).map { m -> m.groupValues[1].toInt() }.toList() }
            assertEquals("Seed $seed: $said", r.cues.map { it.index }, announced)
        }
    }
}
