package app.radspur

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import app.radspur.data.AppDb
import androidx.work.WorkManager
import app.radspur.tracking.RecalcWorker
import app.radspur.sync.SyncWorker
import org.osmdroid.config.Configuration

class RadspurApp : Application() {
    val db by lazy { AppDb.create(this) }
    val prefs by lazy { Prefs(this) }

    override fun onCreate() {
        super.onCreate()
        Configuration.getInstance().apply {
            // OSM tile policy: identify the app with a contact URL.
            userAgentValue = "Radspur/${BuildConfig.VERSION_NAME} (+https://github.com/Maggo787878/Radspur)"
            osmdroidBasePath = cacheDir.resolve("osmdroid")
            osmdroidTileCache = cacheDir.resolve("osmdroid/tiles")
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_TRACKING, "Tour-Aufzeichnung", NotificationManager.IMPORTANCE_LOW)
        )
        // „Handy finden“ gibt es nicht mehr: Reste älterer Versionen entfernen.
        nm.deleteNotificationChannel("find")
        WorkManager.getInstance(this).apply {
            listOf("find-periodic", "find-fast", "find-now").forEach { cancelUniqueWork(it) }
        }
        RecalcWorker.scheduleIfNeeded(this)
        SyncWorker.schedulePeriodic(this)
        SyncWorker.enqueue(this)
    }

    companion object {
        const val CH_TRACKING = "tracking"
    }
}
