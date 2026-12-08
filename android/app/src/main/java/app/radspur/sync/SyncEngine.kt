package app.radspur.sync

import app.radspur.data.Tour
import app.radspur.data.TrackPoint
import app.radspur.net.HttpException
import app.radspur.net.RemoteTour
import app.radspur.net.SyncPage

/** Lokaler Tourenspeicher (Room in der App, Fake im Test). */
interface TourStore {
    suspend fun byClientId(clientId: String): Tour?
    suspend fun finished(): List<Tour>
    suspend fun notUploaded(): List<Tour>
    suspend fun points(tourId: Long): List<TrackPoint>
    suspend fun pointCount(tourId: Long): Int
    suspend fun insertWithPoints(t: Tour, points: List<TrackPoint>): Long
    suspend fun update(t: Tour)
    suspend fun replacePoints(tourId: Long, points: List<TrackPoint>)
    suspend fun deleteByClientId(clientId: String)
    /** Für den Kontowechsel: hochgeladene, abgeschlossene Touren entfernen. */
    suspend fun deleteUploadedFinished()
}

/** Server-Schnittstelle für den Abgleich. */
interface SyncRemote {
    suspend fun syncPage(since: Long, cursor: String): SyncPage
    suspend fun tourPoints(clientId: String): List<TrackPoint>
    suspend fun deleteTour(clientId: String)
    suspend fun uploadTour(t: Tour, points: List<TrackPoint>)
}

/** Dauerhafter Zustand des Abgleichs (SharedPreferences in der App). */
interface SyncState {
    var lastSync: Long
    var owner: String
    var pendingDeletes: Set<String>
}

data class SyncResult(val uploaded: Int, val downloaded: Int, val updated: Int, val deleted: Int, val reuploaded: Int)

/** Was mit einer Tour vom Server passiert. */
sealed interface SyncDecision {
    data class Insert(val fetchPoints: Boolean) : SyncDecision
    data class Overwrite(val fetchPoints: Boolean) : SyncDecision
    data object KeepLocal : SyncDecision
    data object Skip : SyncDecision
}

/**
 * Abgleich App ↔ Server.
 *
 * Reihenfolge: offene Löschungen senden → eigene Touren hochladen → Änderungen holen.
 * Regeln:
 *  - Im Web bearbeitete Touren (edited) gewinnen immer.
 *  - Lokale, noch nicht hochgeladene Änderungen bleiben, sonst gilt der Serverstand.
 *  - Eine laufende Aufzeichnung (endTs = 0) wird nie angefasst.
 *  - Gelöscht wird nur, was ausdrücklich gelöscht wurde (Löschliste des Servers).
 *    Fehlt eine als hochgeladen markierte Tour am Server (z. B. nach einer
 *    Wiederherstellung), wird sie erneut hochgeladen – nicht gelöscht.
 */
class SyncEngine(
    private val store: TourStore,
    private val remote: SyncRemote,
    private val state: SyncState,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val OVERLAP_MS = 60_000L                       // gegen Uhren-/Grenzfälle
        const val FULL_SYNC_AFTER_MS = 300L * 24 * 3600_000  // Server merkt Löschungen 365 Tage

        fun decide(local: Tour?, localPointCount: Int, r: RemoteTour): SyncDecision {
            val needPoints = r.pointCount > 0 && localPointCount != r.pointCount
            return when {
                local == null -> SyncDecision.Insert(fetchPoints = r.pointCount > 0)
                local.endTs == 0L -> SyncDecision.Skip
                r.edited -> SyncDecision.Overwrite(needPoints)
                !local.uploaded -> SyncDecision.KeepLocal
                else -> SyncDecision.Overwrite(needPoints)
            }
        }
    }

    suspend fun run(account: String): SyncResult {
        // Kontowechsel: Touren des vorigen Kontos liegen an dessen Konto am Server.
        if (state.owner != account) {
            if (state.owner.isNotEmpty()) store.deleteUploadedFinished()
            state.owner = account
            state.lastSync = 0
        }

        // 1. Löschungen aus der App
        for (cid in state.pendingDeletes.toList()) {
            remote.deleteTour(cid)
            state.pendingDeletes = state.pendingDeletes - cid
        }

        // 2. Hochladen
        val uploaded = uploadPending()

        // 3. Änderungen holen
        val full = state.lastSync == 0L || clock() - state.lastSync > FULL_SYNC_AFTER_MS
        val since = if (full) 0L else state.lastSync - OVERLAP_MS
        var cursor = ""
        var first: SyncPage? = null
        val seen = HashSet<String>()
        var downloaded = 0; var updated = 0
        do {
            val page = remote.syncPage(since, cursor)
            if (first == null) first = page
            for (r in page.tours) {
                seen += r.clientId
                val local = store.byClientId(r.clientId)
                val count = local?.let { store.pointCount(it.id) } ?: 0
                when (val d = decide(local, count, r)) {
                    is SyncDecision.Insert -> {
                        val pts = if (d.fetchPoints) remote.tourPoints(r.clientId) else emptyList()
                        store.insertWithPoints(r.toTour(), pts); downloaded++
                    }
                    is SyncDecision.Overwrite -> {
                        val t = r.toTour().copy(id = local!!.id)
                        if (t != local) { store.update(t); updated++ }
                        if (d.fetchPoints) store.replacePoints(local.id, remote.tourPoints(r.clientId))
                    }
                    SyncDecision.KeepLocal, SyncDecision.Skip -> {}
                }
            }
            cursor = page.next
        } while (cursor.isNotEmpty())

        var deleted = 0
        for (cid in first!!.deleted) {
            val l = store.byClientId(cid) ?: continue
            if (l.endTs == 0L) continue
            store.deleteByClientId(cid); deleted++
        }

        // Voller Abgleich: am Server fehlende, als hochgeladen markierte Touren erneut senden
        var reuploaded = 0
        if (full) {
            for (t in store.finished()) {
                if (t.uploaded && t.clientId !in seen) { store.update(t.copy(uploaded = false)); reuploaded++ }
            }
            if (reuploaded > 0) uploadPending()
        }

        state.lastSync = first.now
        return SyncResult(uploaded, downloaded, updated, deleted, reuploaded)
    }

    private suspend fun uploadPending(): Int {
        var n = 0
        for (t in store.notUploaded()) {
            try {
                remote.uploadTour(t, store.points(t.id))
                store.update(t.copy(uploaded = true)); n++
            } catch (e: HttpException) {
                if (e.code == 401) throw e // abgemeldet: ganzen Abgleich abbrechen
                // einzelne fehlerhafte Tour (z. B. 400) nicht den ganzen Abgleich blockieren lassen
            }
        }
        return n
    }

    private fun RemoteTour.toTour() = Tour(
        clientId = clientId, name = name, startTs = startTs, endTs = endTs, distanceM = distanceM, movingS = movingS,
        maxSpeed = maxSpeed, elevGain = elevGain, uploaded = true, type = type, source = source,
    )
}
