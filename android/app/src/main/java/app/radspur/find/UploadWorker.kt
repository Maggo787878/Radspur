package app.radspur.find

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.radspur.sync.SyncWorker

/**
 * Früher: nur hochladen. Jetzt läuft alles über den Abgleich (SyncWorker).
 * Die Klasse bleibt, damit bereits eingeplante Aufträge älterer Versionen laufen.
 */
class UploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        SyncWorker.enqueue(applicationContext)
        return Result.success()
    }

    companion object {
        fun enqueue(ctx: Context) = SyncWorker.enqueue(ctx)
    }
}
