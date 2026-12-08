package app.radspur.sync

import app.radspur.data.Tour
import app.radspur.data.TrackPoint
import app.radspur.net.HttpException
import app.radspur.net.RemoteTour
import app.radspur.net.SyncPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Server im Arbeitsspeicher mit derselben Semantik wie server/sync.go. */
class FakeRemote : SyncRemote {
    data class S(var t: RemoteTour, var pts: List<TrackPoint>)
    val tours = LinkedHashMap<String, S>()
    val deleted = HashMap<String, Long>()
    var time = 1_000_000L
    var failWith401 = false
    private fun tick() = ++time
    override suspend fun syncPage(since: Long, cursor: String): SyncPage {
        if (failWith401) throw HttpException(401, "abgemeldet")
        val changed = tours.values.filter { it.t.updated > since }.map { it.t }.sortedBy { it.updated }
        val off = cursor.toIntOrNull() ?: 0
        val page = changed.drop(off).take(2) // kleine Seiten, damit das Blättern getestet wird
        val next = if (off + 2 < changed.size) (off + 2).toString() else ""
        val del = if (cursor.isEmpty()) deleted.filter { it.value > since && it.key !in tours }.keys.toList() else emptyList()
        return SyncPage(time, page, next, del)
    }
    override suspend fun tourPoints(clientId: String) = tours.getValue(clientId).pts
    override suspend fun deleteTour(clientId: String) { if (tours.remove(clientId) != null) deleted[clientId] = tick() }
    override suspend fun uploadTour(t: Tour, points: List<TrackPoint>) {
        if (failWith401) throw HttpException(401, "abgemeldet")
        val ex = tours[t.clientId]
        if (ex != null && ex.t.edited) return // Web-Bearbeitung gewinnt
        tours[t.clientId] = S(RemoteTour(t.clientId, t.name, t.type, t.source, t.startTs, t.endTs, t.distanceM, t.movingS,
            t.maxSpeed, t.elevGain, false, tick(), points.size), points)
        deleted.remove(t.clientId)
    }
    fun webEdit(cid: String, f: (RemoteTour) -> RemoteTour) { tours.getValue(cid).let { it.t = f(it.t).copy(edited = true, updated = tick()) } }
    fun webAdd(t: RemoteTour) { tours[t.clientId] = S(t.copy(updated = tick()), emptyList()) }
    fun webDelete(cid: String) { tours.remove(cid); deleted[cid] = tick() }
}

class SyncEngineTest {
    private fun engine(store: MemoryStore, remote: FakeRemote, state: MemoryState) = SyncEngine(store, remote, state) { remote.time }

    @Test fun twoWaySync() = runBlocking {
        val remote = FakeRemote(); val a = MemoryStore(); val sa = MemoryState()
        val (t1, p1) = recorded("app-1", "Morgenrunde"); val (t2, p2) = recorded("app-2", "Abendrunde")
        a.insertWithPoints(t1, p1); a.insertWithPoints(t2, p2)
        engine(a, remote, sa).run("anna")
        assertEquals(setOf("app-1", "app-2"), remote.tours.keys)
        assertTrue(a.tours.values.all { it.uploaded })

        // Im Web: Zwift nachgetragen, Tour 1 bearbeitet, Tour 2 gelöscht
        remote.webAdd(RemoteTour("manual-z", "Zwift Rennen", "zwift", "manual", 1, 3_900_001, 32500.0, 3900, 0.0, 450.0, false, 0, 0))
        remote.webEdit("app-1") { it.copy(name = "Morgenrunde (zugeschnitten)", distanceM = 15000.0, pointCount = 2) }
        remote.tours.getValue("app-1").pts = remote.tours.getValue("app-1").pts.take(2)
        remote.webDelete("app-2")
        val r = engine(a, remote, sa).run("anna")
        assertEquals("Zwift Rennen", a.byClientId("manual-z")?.name)
        assertEquals(0, a.pointCount(a.byClientId("manual-z")!!.id))
        assertEquals(15000.0, a.byClientId("app-1")!!.distanceM, 0.0)
        assertEquals(2, a.pointCount(a.byClientId("app-1")!!.id))
        assertNull(a.byClientId("app-2"))
        assertEquals(1, r.downloaded); assertEquals(1, r.deleted)

        // Zweites Handy desselben Kontos bekommt alles
        val b = MemoryStore(); val sb = MemoryState()
        engine(b, remote, sb).run("anna")
        assertEquals(setOf("app-1", "manual-z"), b.tours.values.map { it.clientId }.toSet())
        assertEquals(2, b.pointCount(b.byClientId("app-1")!!.id))

        // Löschen auf Handy B → verschwindet am Server und auf Handy A
        b.deleteByClientId("manual-z"); sb.pendingDeletes = setOf("manual-z")
        engine(b, remote, sb).run("anna")
        assertFalse("manual-z" in remote.tours); assertTrue(sb.pendingDeletes.isEmpty())
        engine(a, remote, sa).run("anna")
        assertNull(a.byClientId("manual-z"))
    }

    @Test fun localPendingChangesAndActiveRecordingAreKept() = runBlocking {
        val remote = FakeRemote(); val a = MemoryStore(); val sa = MemoryState()
        val (t1, p1) = recorded("app-1", "Runde")
        val id = a.insertWithPoints(t1, p1)
        engine(a, remote, sa).run("anna")
        // lokal geändert (z. B. Nachberechnung), Upload scheitert noch nicht – aber Server hat parallel umbenannt (nicht edited)
        a.update(a.tours.getValue(id).copy(distanceM = 19000.0, uploaded = false))
        remote.tours.getValue("app-1").t = remote.tours.getValue("app-1").t.copy(name = "Server-Name", updated = remote.time + 1)
        remote.time += 1
        val state = SyncEngine.decide(a.tours.getValue(id), 3, remote.tours.getValue("app-1").t)
        assertEquals(SyncDecision.KeepLocal, state)
        // laufende Aufzeichnung wird nie überschrieben
        val active = a.tours.getValue(id).copy(endTs = 0)
        assertEquals(SyncDecision.Skip, SyncEngine.decide(active, 3, remote.tours.getValue("app-1").t.copy(edited = true)))
        // Web-Bearbeitung gewinnt gegen lokale Änderung
        assertTrue(SyncEngine.decide(a.tours.getValue(id), 3, remote.tours.getValue("app-1").t.copy(edited = true)) is SyncDecision.Overwrite)
    }

    @Test fun webEditBeatsReupload() = runBlocking {
        val remote = FakeRemote(); val a = MemoryStore(); val sa = MemoryState()
        val (t1, p1) = recorded("app-1", "Runde", km = 31.5); val id = a.insertWithPoints(t1, p1)
        engine(a, remote, sa).run("anna")
        remote.webEdit("app-1") { it.copy(distanceM = 25500.0) }
        // App rechnet lokal neu (alter Wert) und will hochladen → Server ignoriert, App übernimmt Web-Stand
        a.update(a.tours.getValue(id).copy(distanceM = 31000.0, uploaded = false))
        engine(a, remote, sa).run("anna")
        assertEquals(25500.0, a.tours.getValue(id).distanceM, 0.0)
        assertEquals(25500.0, remote.tours.getValue("app-1").t.distanceM, 0.0)
    }

    @Test fun serverRestoreReuploadsInsteadOfDeleting() = runBlocking {
        val remote = FakeRemote(); val a = MemoryStore(); val sa = MemoryState()
        val (t1, p1) = recorded("app-1", "Runde"); a.insertWithPoints(t1, p1)
        engine(a, remote, sa).run("anna")
        val fresh = FakeRemote().also { it.time = remote.time + 10 } // Server aus altem Backup: Tour fehlt, keine Löschung
        sa.lastSync = 0 // voller Abgleich (z. B. nach > 300 Tagen)
        val r = engine(a, fresh, sa).run("anna")
        assertNotNull(a.byClientId("app-1"))
        assertEquals(1, r.reuploaded)
        assertTrue("app-1" in fresh.tours)
    }

    @Test fun accountSwitchReplacesUploadedTours() = runBlocking {
        val anna = FakeRemote(); val bert = FakeRemote(); val store = MemoryStore(); val st = MemoryState()
        val (t1, p1) = recorded("a-1", "Annas Tour"); store.insertWithPoints(t1, p1)
        engine(store, anna, st).run("anna")
        bert.webAdd(RemoteTour("b-1", "Berts Tour", "bike", "manual", 1, 2, 5000.0, 600, 0.0, 0.0, false, 0, 0))
        engine(store, bert, st).run("bert")
        assertEquals(listOf("Berts Tour"), store.tours.values.map { it.name })
        assertFalse("a-1" in bert.tours) // Annas Tour landet nicht bei Bert
    }

    @Test fun unauthorizedAbortsWithoutDataLoss() = runBlocking {
        val remote = FakeRemote(); val a = MemoryStore(); val sa = MemoryState()
        val (t1, p1) = recorded("app-1", "Runde"); a.insertWithPoints(t1, p1)
        remote.failWith401 = true
        assertTrue(runCatching { engine(a, remote, sa).run("anna") }.exceptionOrNull() is HttpException)
        assertFalse(a.byClientId("app-1")!!.uploaded)
        assertEquals(0L, sa.lastSync)
    }
}
