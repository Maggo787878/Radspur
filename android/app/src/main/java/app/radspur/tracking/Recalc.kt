package app.radspur.tracking

import android.content.Context
import androidx.work.*
import app.radspur.app
import app.radspur.data.Tour
import app.radspur.data.TrackPoint
import app.radspur.find.UploadWorker
import kotlin.math.abs

object TourRecalc {
    /** Berechnet eine Tour aus ihren Punkten neu; liefert Tour und bereinigte Punkte. */
    fun recalc(tour: Tour, points: List<TrackPoint>): Pair<Tour, List<TrackPoint>> {
        val calc = TourCalculator.forSport(tour.sport)
        val kept = points.filter { p ->
            calc.add(Fix(p.ts, p.lat, p.lon, p.alt, p.acc, p.speed))
        }
        return tour.copy(
            distanceM = calc.distanceM, movingS = calc.movingS,
            maxSpeed = calc.maxSpeed, elevGain = calc.elevGain,
        ) to kept
    }

    /** Merkliche Änderung (mehr als 0,5 % Distanz oder 1 km/h Höchstgeschwindigkeit)? */
    fun changed(a: Tour, b: Tour) =
        abs(a.distanceM - b.distanceM) > a.distanceM * 0.005 || abs(a.maxSpeed - b.maxSpeed) > 0.28 ||
            abs(a.movingS - b.movingS) > 30 || abs(a.elevGain - b.elevGain) > 10
}

/**
 * Einmalig nach dem Update: alle Touren mit der verbesserten GPS-Filterung neu berechnen,
 * Zickzack-Punkte entfernen und geänderte Touren erneut zum Server hochladen.
 */
class RecalcWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        val dao = app.db.tours()
        var updated = 0
        for (t in dao.allFinished()) {
            val pts = dao.points(t.id)
            if (pts.size < 2 || t.source != Tour.SOURCE_APP) continue // nur Handy-Aufzeichnungen
            val (nt, kept) = TourRecalc.recalc(t, pts)
            if (!TourRecalc.changed(t, nt) || kept.size < 2) continue
            dao.replacePoints(t.id, kept)
            dao.update(nt.copy(uploaded = false))
            updated++
        }
        app.prefs.recalcVersion = VERSION
        if (updated > 0 && app.prefs.configured) UploadWorker.enqueue(applicationContext)
        return Result.success()
    }

    companion object {
        const val VERSION = 2
        fun scheduleIfNeeded(ctx: Context) {
            if (ctx.app.prefs.recalcVersion >= VERSION) return
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "recalc-v$VERSION", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<RecalcWorker>().build()
            )
        }
    }
}
