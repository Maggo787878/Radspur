package app.radspur.net

import app.radspur.Prefs
import app.radspur.data.Tour
import app.radspur.data.TrackPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class Command(val id: Long, val type: String)

data class LocationReport(
    val ts: Long, val lat: Double, val lon: Double,
    val acc: Float?, val alt: Double?, val speed: Float?,
    val battery: Int?, val charging: Boolean?, val source: String,
)

/** Tour-Metadaten vom Server (Abgleich, ohne Punkte). */
data class RemoteTour(
    val clientId: String, val name: String, val type: String, val source: String,
    val startTs: Long, val endTs: Long, val distanceM: Double, val movingS: Long,
    val maxSpeed: Double, val elevGain: Double, val edited: Boolean, val updated: Long, val pointCount: Int,
)

data class SyncPage(val now: Long, val tours: List<RemoteTour>, val next: String, val deleted: List<String>)

/** Routenplanung: Ort aus der Suche bzw. Punkt der Route. */
data class Place(val name: String, val lat: Double, val lon: Double)

data class RouteProfile(val id: String, val label: String)

/** Abbiegehinweis: Index im Streckenverlauf, BRouter-Kürzel und deutsche Ansage. */
data class RouteTurn(val index: Int, val cmd: String, val text: String)

data class PlannedRoute(
    val track: List<Pair<Double, Double>>, val distanceM: Double, val ascendM: Double, val descendM: Double,
    val timeS: Long, val turns: List<RouteTurn>,
) {
    /** Abbiegungen, die angezeigt werden („Geradeaus“ und Luftlinie nicht). */
    val cues get() = turns.filter { it.cmd != "C" && it.cmd != "BL" && it.index in track.indices }

    companion object {
        fun parse(json: String): PlannedRoute {
            val o = JSONObject(json)
            val tr = o.getJSONArray("track")
            val turns = o.optJSONArray("turns") ?: JSONArray()
            return PlannedRoute(
                (0 until tr.length()).map { tr.getJSONArray(it).let { p -> p.getDouble(0) to p.getDouble(1) } },
                o.getDouble("distanceM"), o.optDouble("ascendM", 0.0), o.optDouble("descendM", 0.0), o.optLong("timeS"),
                (0 until turns.length()).map { turns.getJSONObject(it).let { t -> RouteTurn(t.getInt("i"), t.getString("cmd"), t.optString("text")) } },
            )
        }
    }
}

/** Standard-Profile, falls der Server (noch) keine liefert – gleiche wie in der Weboberfläche. */
val defaultRouteProfiles = listOf(
    RouteProfile("trekking", "Trekking-/Tourenrad"), RouteProfile("fastbike", "Rennrad"), RouteProfile("gravel", "Gravel"),
    RouteProfile("mtb", "Mountainbike"), RouteProfile("safety", "Sicher (wenig Verkehr)"), RouteProfile("hiking-mountain", "Zu Fuß / Laufen"),
)

/** HTTP-Fehler mit Statuscode (z. B. 401 → abgemeldet). */
class HttpException(val code: Int, message: String) : IOException(message)

/**
 * Client für den Radspur-Server (HttpURLConnection + org.json, ohne Zusatzbibliotheken).
 * Adresse und Token kommen über Funktionen, damit der Client auch in JVM-Tests läuft.
 */
class Api(private val baseUrl: () -> String, private val token: () -> String) {

    constructor(prefs: Prefs) : this({ if (prefs.configured) prefs.serverUrl else "" }, { prefs.deviceToken })


    companion object {
        /**
         * Meldet das Handy mit Benutzername + Passwort an und liefert das Geräte-Token.
         * Das Passwort wird nicht gespeichert.
         */
        suspend fun login(serverUrl: String, username: String, password: String, device: String): String =
            withContext(Dispatchers.IO) {
                val conn = URL(serverUrl.trimEnd('/') + "/api/device/login").openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 30_000
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    val body = JSONObject().put("username", username).put("password", password).put("device", device)
                    conn.outputStream.use { it.write(body.toString().toByteArray()) }
                    val code = conn.responseCode
                    if (code != 200) {
                        val msg = conn.errorStream?.bufferedReader()?.use { it.readText() }?.trim().orEmpty()
                        throw IOException(msg.ifEmpty { "HTTP $code" })
                    }
                    JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).getString("token")
                } finally {
                    conn.disconnect()
                }
            }
    }


    private suspend fun request(method: String, path: String, body: String? = null): String = withContext(Dispatchers.IO) {
        val base = baseUrl()
        if (base.isEmpty()) throw IOException("Server nicht konfiguriert")
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("Authorization", "Bearer " + token())
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val msg = conn.errorStream?.bufferedReader()?.use { it.readText() }?.trim().orEmpty()
                throw HttpException(
                    code,
                    when (code) {
                        401 -> "Nicht angemeldet oder Konto gesperrt – bitte in den Einstellungen neu anmelden"
                        409 -> "Tour-ID gehört einem anderen Benutzer"
                        else -> msg.ifEmpty { "HTTP $code" }
                    }
                )
            }
            if (code == 204) "" else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun post(path: String, body: String) = request("POST", path, body)

    /** Abgleich: geänderte Touren seit [since] (ms), seitenweise über [cursor]. */
    suspend fun syncPage(since: Long, cursor: String): SyncPage {
        val o = JSONObject(request("GET", "/api/device/sync?since=$since&cursor=" + java.net.URLEncoder.encode(cursor, "UTF-8")))
        val arr = o.getJSONArray("tours")
        val tours = (0 until arr.length()).map {
            val t = arr.getJSONObject(it)
            RemoteTour(
                t.getString("clientId"), t.getString("name"), t.getString("type"), t.optString("source", "app"),
                t.getLong("startTs"), t.getLong("endTs"), t.getDouble("distanceM"), t.getLong("movingS"),
                t.getDouble("maxSpeed"), t.getDouble("elevGain"), t.optBoolean("edited"), t.getLong("updated"), t.optInt("pointCount"),
            )
        }
        val del = o.optJSONArray("deleted") ?: JSONArray()
        return SyncPage(o.getLong("now"), tours, o.optString("next", ""), (0 until del.length()).map { del.getString(it) })
    }

    /** Streckenpunkte einer Tour (tourId wird beim Speichern gesetzt). */
    suspend fun tourPoints(clientId: String): List<TrackPoint> {
        val arr = JSONArray(request("GET", "/api/device/tours/" + java.net.URLEncoder.encode(clientId, "UTF-8") + "/points"))
        return (0 until arr.length()).map {
            val p = arr.getJSONObject(it)
            TrackPoint(
                tourId = 0, ts = p.getLong("ts"), lat = p.getDouble("lat"), lon = p.getDouble("lon"),
                alt = if (p.has("alt")) p.getDouble("alt") else null,
                speed = if (p.has("speed")) p.getDouble("speed").toFloat() else null,
                acc = if (p.has("acc")) p.getDouble("acc").toFloat() else null,
            )
        }
    }

    /** Tour am Server löschen (idempotent). */
    suspend fun deleteTour(clientId: String) {
        request("DELETE", "/api/device/tours/" + java.net.URLEncoder.encode(clientId, "UTF-8"))
    }

    /** Sends positions and returns the commands waiting on the server. */
    suspend fun reportLocations(locs: List<LocationReport>): List<Command> {
        val arr = JSONArray()
        locs.forEach { l ->
            arr.put(JSONObject().apply {
                put("ts", l.ts); put("lat", l.lat); put("lon", l.lon)
                l.acc?.let { put("acc", it.toDouble()) }
                l.alt?.let { put("alt", it) }
                l.speed?.let { put("speed", it.toDouble()) }
                l.battery?.let { put("battery", it) }
                l.charging?.let { put("charging", it) }
                put("source", l.source)
            })
        }
        val resp = JSONObject(post("/api/device/locations", arr.toString()))
        val cmds = resp.optJSONArray("commands") ?: return emptyList()
        return (0 until cmds.length()).map {
            val c = cmds.getJSONObject(it)
            Command(c.getLong("id"), c.getString("type"))
        }
    }

    suspend fun ack(id: Long) {
        post("/api/device/commands/$id/ack", "{}")
    }

    // ---------- Routenplanung (Berechnung am Server mit BRouter) ----------

    suspend fun routeProfiles(): List<RouteProfile> {
        val a = JSONArray(request("GET", "/api/device/route-profiles"))
        return (0 until a.length()).map { a.getJSONObject(it).let { p -> RouteProfile(p.getString("id"), p.getString("label")) } }
    }

    suspend fun geocode(q: String): List<Place> {
        val a = JSONArray(request("GET", "/api/device/geocode?q=" + java.net.URLEncoder.encode(q, "UTF-8")))
        return (0 until a.length()).map { a.getJSONObject(it).let { p -> Place(p.getString("name"), p.getDouble("lat"), p.getDouble("lon")) } }
    }

    private fun routeBody(name: String, profile: String, points: List<Place>) = JSONObject().apply {
        put("name", name); put("profile", profile)
        put("waypoints", JSONArray().apply { points.forEach { put(JSONArray().put(it.lat).put(it.lon)) } })
    }.toString()

    suspend fun routeCalc(profile: String, points: List<Place>): PlannedRoute =
        PlannedRoute.parse(post("/api/device/route-calc", routeBody("", profile, points)))

    /** GPX zum Teilen, ohne zu speichern; format "osmand" (Sprachansage) oder "" (Radcomputer). */
    suspend fun routeGpx(name: String, profile: String, points: List<Place>, format: String): String =
        post("/api/device/route-gpx" + if (format.isEmpty()) "" else "?format=$format", routeBody(name, profile, points))

    /** Speichert die Route am Server (erscheint in der Weboberfläche unter Routen). */
    suspend fun saveRoute(name: String, profile: String, points: List<Place>): Long =
        JSONObject(post("/api/device/routes", routeBody(name, profile, points))).getLong("id")

    suspend fun uploadTour(t: Tour, points: List<TrackPoint>) {
        val pts = JSONArray()
        points.forEach { p ->
            pts.put(JSONObject().apply {
                put("ts", p.ts); put("lat", p.lat); put("lon", p.lon)
                p.alt?.let { put("alt", it) }
                p.speed?.let { put("speed", it.toDouble()) }
                p.acc?.let { put("acc", it.toDouble()) }
            })
        }
        val body = JSONObject().apply {
            put("clientId", t.clientId); put("name", t.name)
            put("type", t.type)
            put("source", t.source)
            put("startTs", t.startTs); put("endTs", t.endTs)
            put("distanceM", t.distanceM); put("movingS", t.movingS)
            put("maxSpeed", t.maxSpeed); put("elevGain", t.elevGain)
            put("points", pts)
        }
        post("/api/device/tours", body.toString())
    }
}
