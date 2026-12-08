package app.radspur.export

import app.radspur.data.Sport
import app.radspur.data.Tour
import app.radspur.data.TrackPoint
import app.radspur.tracking.Fix
import app.radspur.tracking.TourCalculator
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

/** Ergebnis eines GPX-Imports: Tour (noch ohne DB-ID) und Punkte. */
data class GpxImport(val tour: Tour, val points: List<TrackPoint>, val detectedSport: Sport)

class GpxImportException(message: String) : Exception(message)

/**
 * Liest GPX-Dateien von Radcomputern, Garmin Connect, Strava, Zwift …
 * Gleiche Regeln wie der Server (server/tourimport.go), insbesondere dieselbe
 * clientId – so landet dieselbe Datei aus App und Web nur einmal am Server.
 */
object GpxImporter {

    private class P(val lat: Double, val lon: Double, var ele: Double? = null, var time: Long? = null)

    private class Handler : DefaultHandler() {
        var name = ""; var type = ""; var creator = ""
        val trk = ArrayList<P>(); val rte = ArrayList<P>()
        private var cur: P? = null
        private val path = ArrayList<String>()
        private val text = StringBuilder()

        override fun startElement(uri: String?, localName: String?, qName: String, attrs: Attributes) {
            val n = local(localName, qName)
            path += n; text.setLength(0)
            when (n) {
                "gpx" -> creator = attr(attrs, "creator").lowercase()
                "trkpt", "rtept" -> {
                    val lat = attr(attrs, "lat").toDoubleOrNull(); val lon = attr(attrs, "lon").toDoubleOrNull()
                    cur = if (lat != null && lon != null) P(lat, lon) else null
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) { text.append(ch, start, length) }

        override fun endElement(uri: String?, localName: String?, qName: String) {
            val n = local(localName, qName)
            val v = text.toString().trim()
            val parent = if (path.size >= 2) path[path.size - 2] else ""
            val c = cur
            when {
                c != null && n == "ele" -> c.ele = v.toDoubleOrNull()
                c != null && n == "time" -> c.time = parseTime(v)
                n == "trkpt" -> { c?.let { trk += it }; cur = null }
                n == "rtept" -> { c?.let { rte += it }; cur = null }
                n == "name" && (parent == "trk" || (parent == "metadata" && name.isEmpty())) -> name = v
                n == "type" && parent == "trk" -> type = v.lowercase()
            }
            text.setLength(0)
            if (path.isNotEmpty()) path.removeAt(path.size - 1)
        }

        private fun local(localName: String?, qName: String) = (localName?.takeIf { it.isNotEmpty() } ?: qName).substringAfter(':')
        private fun attr(a: Attributes, n: String) = (0 until a.length).firstOrNull { a.getLocalName(it).ifEmpty { a.getQName(it) } == n }?.let { a.getValue(it) } ?: ""
    }

    fun parseTime(v: String): Long? = runCatching { OffsetDateTime.parse(v).toInstant().toEpochMilli() }
        .recoverCatching { Instant.parse(v).toEpochMilli() }.getOrNull()

    /** Sportart wie am Server: Zwift (Typ/Creator/Name), Laufen/Wandern, sonst Rad. */
    fun detectSport(type: String, creator: String, name: String): Sport {
        val all = "$type $creator $name".lowercase()
        if ("zwift" in all || "virtual" in type) return Sport.ZWIFT
        if (listOf("run", "lauf", "walk", "hik", "wander", "trail").any { it in type }) return Sport.RUN
        return Sport.BIKE
    }

    fun read(input: InputStream, sportOverride: Sport? = null, nameOverride: String? = null): GpxImport {
        val h = Handler()
        try {
            val f = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
            // Kein Nachladen externer Entitäten/DTDs (XXE)
            runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            f.newSAXParser().parse(input, h)
        } catch (e: Exception) {
            throw GpxImportException("Datei ist kein gültiges GPX")
        }
        val pts = (h.trk.ifEmpty { h.rte }).filter { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 && !(it.lat == 0.0 && it.lon == 0.0) }
        if (pts.size < 2) throw GpxImportException("GPX enthält keinen Track")
        val start = pts.first().time; val end = pts.last().time
        if (start == null || end == null) throw GpxImportException("GPX enthält keine Zeitstempel (geplante Route?) – Tour bitte von Hand eintragen")

        val detected = detectSport(h.type, h.creator, h.name)
        val sport = sportOverride ?: detected
        val calc = TourCalculator.forSport(sport)
        val points = pts.map { p ->
            val ts = p.time ?: start
            calc.add(Fix(ts, p.lat, p.lon, p.ele))
            TrackPoint(tourId = 0, ts = ts, lat = p.lat, lon = p.lon, alt = p.ele, speed = null, acc = null)
        }
        val name = nameOverride?.trim()?.takeIf { it.isNotEmpty() } ?: h.name.ifEmpty { defaultName(sport, start) }
        val tour = Tour(
            clientId = clientId(start, end, pts.first().lat, pts.first().lon, pts.size), name = name.take(100),
            startTs = start, endTs = end, distanceM = Math.round(calc.distanceM).toDouble(), movingS = calc.movingS,
            maxSpeed = calc.maxSpeed, elevGain = Math.round(calc.elevGain).toDouble(), type = sport.id, source = Tour.SOURCE_GPX,
        )
        return GpxImport(tour, points, detected)
    }

    /** Identisch zum Server: sha256("%d|%d|%.5f|%.5f|%d"), erste 12 Byte, Präfix „gpx-“. */
    fun clientId(start: Long, end: Long, lat: Double, lon: Double, n: Int): String {
        val key = String.format(Locale.US, "%d|%d|%.5f|%.5f|%d", start, end, lat, lon, n)
        val h = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return "gpx-" + h.take(12).joinToString("") { "%02x".format(it) }
    }

    fun defaultName(sport: Sport, ts: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val prefix = when (sport) { Sport.RUN -> "Lauf"; Sport.ZWIFT -> "Zwift"; Sport.BIKE -> "Radtour" }
        return prefix + " " + java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", Locale.GERMAN)
            .format(Instant.ofEpochMilli(ts).atZone(zone))
    }
}
