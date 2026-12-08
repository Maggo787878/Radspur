package app.radspur.sync

import app.radspur.data.Tour
import app.radspur.data.TrackPoint

/** Tourenspeicher im Arbeitsspeicher (verhält sich wie die Room-Abfragen). */
class MemoryStore : TourStore {
    val tours = LinkedHashMap<Long, Tour>()
    val pts = HashMap<Long, List<TrackPoint>>()
    private var nextId = 1L
    override suspend fun byClientId(clientId: String) = tours.values.firstOrNull { it.clientId == clientId }
    override suspend fun finished() = tours.values.filter { it.endTs > 0 }
    override suspend fun notUploaded() = tours.values.filter { it.endTs > 0 && !it.uploaded }
    override suspend fun points(tourId: Long) = pts[tourId].orEmpty()
    override suspend fun pointCount(tourId: Long) = pts[tourId]?.size ?: 0
    override suspend fun insertWithPoints(t: Tour, points: List<TrackPoint>): Long {
        val id = nextId++
        tours[id] = t.copy(id = id); pts[id] = points.map { it.copy(tourId = id) }
        return id
    }
    override suspend fun update(t: Tour) { tours[t.id] = t }
    override suspend fun replacePoints(tourId: Long, points: List<TrackPoint>) { pts[tourId] = points.map { it.copy(tourId = tourId) } }
    override suspend fun deleteByClientId(clientId: String) {
        tours.values.filter { it.clientId == clientId }.forEach { tours.remove(it.id); pts.remove(it.id) }
    }
    override suspend fun deleteUploadedFinished() {
        tours.values.filter { it.uploaded && it.endTs > 0 }.forEach { tours.remove(it.id); pts.remove(it.id) }
    }
    fun byName(n: String) = tours.values.firstOrNull { it.name == n }
}

class MemoryState : SyncState {
    override var lastSync = 0L
    override var owner = ""
    override var pendingDeletes: Set<String> = emptySet()
}

fun recorded(cid: String, name: String, km: Double = 20.0, n: Int = 3) = Tour(
    clientId = cid, name = name, startTs = 1_795_000_000_000, endTs = 1_795_003_600_000,
    distanceM = km * 1000, movingS = 3500, maxSpeed = 9.0, elevGain = 120.0,
) to List(n) { i -> TrackPoint(tourId = 0, ts = 1_795_000_000_000 + i * 2000L, lat = 47.8 + i * 0.001, lon = 13.04, alt = 420.0, speed = 7f, acc = 5f) }
