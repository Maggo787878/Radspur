package app.radspur.sync

import app.radspur.net.Api
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files

/**
 * Ende-zu-Ende: echte App-Logik (SyncEngine + Api) gegen den echten Go-Server.
 * Läuft nur, wenn RADSPUR_SERVER_BIN auf ein gebautes Server-Programm zeigt:
 *   (cd server && go build -o /tmp/radspur-server .) && RADSPUR_SERVER_BIN=/tmp/radspur-server ./gradlew testDebugUnitTest
 */
class ServerSyncIntegrationTest {
    private var proc: Process? = null
    private var brouter: ServerSocket? = null
    private lateinit var base: String
    private val pw = "admin-pass-123"
    private var cookie = ""

    @Before fun start() {
        val bin = System.getenv("RADSPUR_SERVER_BIN")
        assumeTrue("RADSPUR_SERVER_BIN nicht gesetzt – Integrationstest übersprungen", bin != null && File(bin).canExecute())
        // BRouter-Ersatz: liefert die echte, aufgezeichnete Antwort Salzburg → Hallein
        val fixture = File("../../server/testdata/brouter_turns.geojson").takeIf { it.exists() } ?: File("../server/testdata/brouter_turns.geojson")
        val body = fixture.readBytes()
        val bs = ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress()).also { brouter = it }
        Thread {
            while (!bs.isClosed) runCatching {
                bs.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    while (r.readLine()?.isNotEmpty() == true) { /* Anfrage überspringen */ }
                    c.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body); flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val port = ServerSocket(0).use { it.localPort }
        val dir = Files.createTempDirectory("radspur").toFile()
        base = "http://127.0.0.1:$port"
        proc = ProcessBuilder(bin).apply {
            environment().putAll(mapOf("ADMIN_PASSWORD" to pw, "DB_PATH" to "$dir/t.db", "LISTEN" to "127.0.0.1:$port", "SECURE_COOKIE" to "false",
                "BROUTER_URL" to "http://127.0.0.1:${bs.localPort}"))
            redirectErrorStream(true); redirectOutput(File(dir, "server.log"))
        }.start()
        repeat(50) { if (runCatching { (URL("$base/healthz").openConnection() as HttpURLConnection).responseCode == 200 }.getOrDefault(false)) return; Thread.sleep(100) }
        fail("Server startet nicht")
    }

    @After fun stop() { proc?.destroy(); brouter?.close() }

    // --- Weboberfläche (Session-Cookie) ---
    private fun web(method: String, path: String, body: String? = null): String {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method; c.instanceFollowRedirects = false
        c.setRequestProperty("Cookie", cookie); c.setRequestProperty("X-Radspur", "1")
        if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        assertTrue("$method $path → $code", code in 200..399)
        return if (code == 204 || code >= 300) "" else c.inputStream.bufferedReader().readText()
    }
    private fun webLogin() {
        val c = URL("$base/login").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.instanceFollowRedirects = false; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write("username=admin&password=$pw".toByteArray()) }
        assertEquals(303, c.responseCode)
        cookie = c.headerFields["Set-Cookie"]!!.first().substringBefore(';')
    }
    private fun webTours(): Map<String, JSONObject> {
        val a = JSONArray(web("GET", "/api/web/tours"))
        return (0 until a.length()).associate { a.getJSONObject(it).let { o -> o.getString("clientId") to o } }
    }

    private fun phone(name: String): Triple<MemoryStore, MemoryState, Api> {
        val token = runBlocking { Api.login(base, "admin", pw, name) }
        return Triple(MemoryStore(), MemoryState(), Api({ base }, { token }))
    }
    private fun sync(p: Triple<MemoryStore, MemoryState, Api>) = runBlocking { SyncEngine(p.first, ApiRemote(p.third), p.second).run("admin") }

    @Test fun twoPhonesAndWebStayInSync() {
        val a = phone("Handy A")
        runBlocking {
            recorded("app-1", "Morgenrunde", n = 5).let { (t, p) -> a.first.insertWithPoints(t, p) }
            recorded("app-2", "Abendrunde").let { (t, p) -> a.first.insertWithPoints(t, p) }
        }
        assertEquals(2, sync(a).uploaded)

        // Weboberfläche: Zwift nachtragen, Tour 1 zuschneiden, Tour 2 löschen
        webLogin()
        web("POST", "/api/web/tours/manual", """{"name":"Zwift Rennen","type":"zwift","startTs":${System.currentTimeMillis() - 86_400_000},"distanceM":32500,"movingS":3900,"elevGain":450}""")
        val ids = webTours()
        web("POST", "/api/web/tours/${ids.getValue("app-1").getLong("id")}/trim", """{"from":0,"to":2}""")
        web("DELETE", "/api/web/tours/${ids.getValue("app-2").getLong("id")}")

        // Handy A übernimmt alles
        val r = sync(a)
        val zwift = a.first.byName("Zwift Rennen")
        assertNotNull("Zwift-Tour fehlt auf Handy A", zwift)
        assertEquals("zwift", zwift!!.type)
        assertEquals("manual", zwift.source)
        assertEquals(3, runBlocking { a.first.pointCount(a.first.byClientId("app-1")!!.id) }) // zugeschnitten
        assertNull("gelöschte Tour noch auf Handy A", runBlocking { a.first.byClientId("app-2") })
        assertEquals(1, r.deleted)

        // Neues Handy B desselben Kontos bekommt den aktuellen Stand
        val b = phone("Handy B")
        sync(b)
        assertEquals(setOf("Morgenrunde", "Zwift Rennen"), b.first.tours.values.map { it.name }.toSet())
        assertEquals(3, runBlocking { b.first.pointCount(b.first.byClientId("app-1")!!.id) })

        // Löschen auf Handy B → am Server und auf Handy A weg
        val zid = b.first.byName("Zwift Rennen")!!.clientId
        runBlocking { b.first.deleteByClientId(zid) }; b.second.pendingDeletes = setOf(zid)
        sync(b)
        assertFalse("am Server noch vorhanden", zid in webTours())
        sync(a)
        assertNull("auf Handy A noch vorhanden", a.first.byName("Zwift Rennen"))

        // In der App nachgetragen → im Web und auf Handy B
        runBlocking { a.first.insertWithPoints(recorded("manual-app", "Rolle", n = 0).first.copy(source = "manual"), emptyList()) }
        sync(a); sync(b)
        assertTrue("manual-app" in webTours())
        assertNotNull(runBlocking { b.first.byClientId("manual-app") })
    }

    @Test fun routePlanningFromApp() {
        val api = phone("Handy A").third
        val salzburg = app.radspur.net.Place("Salzburg", 47.8095, 13.0437)
        val hallein = app.radspur.net.Place("Hallein", 47.6830, 13.0970)
        runBlocking {
            val profiles = api.routeProfiles()
            assertEquals(app.radspur.net.defaultRouteProfiles, profiles) // App-Standard = Server
            val r = api.routeCalc("gravel", listOf(salzburg, hallein))
            assertEquals(366, r.track.size)
            assertEquals(16950.0, r.distanceM, 0.1)
            assertEquals(32, r.cues.size)
            assertEquals("Scharf links abbiegen", r.cues.first().text)
            assertEquals(47.8095, r.track.first().first, 0.001)
            val osm = api.routeGpx("Nach Hallein", "gravel", listOf(salzburg, hallein), "osmand")
            assertTrue(osm.contains("<turn>RNDB3</turn>") && osm.contains("<desc>Im Kreisverkehr 3. Ausfahrt nehmen</desc>"))
            val bike = api.routeGpx("Nach Hallein", "gravel", listOf(salzburg, hallein), "")
            assertEquals(32, Regex("<wpt ").findAll(bike).count())
            api.saveRoute("Nach Hallein", "gravel", listOf(salzburg, hallein))
        }
        webLogin()
        assertTrue(web("GET", "/api/web/routes").contains("Nach Hallein"))
    }
}
