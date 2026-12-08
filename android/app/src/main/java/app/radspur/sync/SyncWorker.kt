package app.radspur.sync

import android.content.Context
import androidx.work.*
import app.radspur.Prefs
import app.radspur.app
import app.radspur.data.Tour
import app.radspur.data.TourDao
import app.radspur.data.TrackPoint
import app.radspur.net.Api
import java.util.concurrent.TimeUnit

class RoomTourStore(private val dao: TourDao) : TourStore {
    override suspend fun byClientId(clientId: String) = dao.byClientId(clientId)
    override suspend fun finished() = dao.allFinished()
    override suspend fun notUploaded() = dao.notUploaded()
    override suspend fun points(tourId: Long) = dao.points(tourId)
    override suspend fun pointCount(tourId: Long) = dao.pointCount(tourId)
    override suspend fun insertWithPoints(t: Tour, points: List<TrackPoint>) = dao.insertWithPoints(t, points)
    override suspend fun update(t: Tour) = dao.update(t)
    override suspend fun replacePoints(tourId: Long, points: List<TrackPoint>) = dao.replacePoints(tourId, points)
    override suspend fun deleteByClientId(clientId: String) = dao.deleteByClientId(clientId)
    override suspend fun deleteUploadedFinished() = dao.deleteUploadedFinished()
}

class ApiRemote(private val api: Api) : SyncRemote {
    override suspend fun syncPage(since: Long, cursor: String) = api.syncPage(since, cursor)
    override suspend fun tourPoints(clientId: String) = api.tourPoints(clientId)
    override suspend fun deleteTour(clientId: String) = api.deleteTour(clientId)
    override suspend fun uploadTour(t: Tour, points: List<TrackPoint>) = api.uploadTour(t, points)
}

class PrefsSyncState(private val p: Prefs) : SyncState {
    override var lastSync by p::lastSync
    override var owner by p::syncOwner
    override var pendingDeletes by p::pendingDeletes
}

/** Abgleich App ↔ Server im Hintergrund (einmalig oder alle 6 Stunden). */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        val prefs = app.prefs
        if (!prefs.configured) return Result.success()
        return try {
            // Konto: Benutzername; beim alten gemeinsamen Token der Server-Admin
            val account = prefs.username.ifEmpty { "token@" + prefs.serverUrl }
            SyncEngine(RoomTourStore(app.db.tours()), ApiRemote(Api(prefs)), PrefsSyncState(prefs)).run(account)
            prefs.lastSyncShown = System.currentTimeMillis()
            prefs.syncError = ""
            Result.success()
        } catch (e: Exception) {
            prefs.syncError = e.message ?: e.javaClass.simpleName
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val NOW = "sync-now"
        private const val PERIODIC = "sync-periodic"
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Sofort abgleichen (läuft ein Abgleich, wird dieser danach wiederholt). */
        fun enqueue(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                NOW, ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(network)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
            )
        }

        fun schedulePeriodic(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS).setConstraints(network).build()
            )
        }
    }
}
