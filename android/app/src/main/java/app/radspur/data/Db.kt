package app.radspur.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** Sportart einer Tour. Der Wert wird so in DB und Server-API gespeichert. */
enum class Sport(val id: String, val label: String, val recordable: Boolean = true) {
    BIKE("bike", "Rad"),
    RUN("run", "Laufen"),
    /** Indoor auf der Rolle – nur nachtragen, nicht live aufzeichnen (kein GPS). */
    ZWIFT("zwift", "Zwift", recordable = false);

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: BIKE
    }
}

@Entity(tableName = "tours", indices = [Index("clientId", unique = true)])
data class Tour(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val clientId: String,
    val name: String,
    val startTs: Long,
    /** 0 while the tour is being recorded. */
    val endTs: Long = 0,
    val distanceM: Double = 0.0,
    val movingS: Long = 0,
    val maxSpeed: Double = 0.0,
    val elevGain: Double = 0.0,
    val uploaded: Boolean = false,
    @ColumnInfo(defaultValue = "bike") val type: String = Sport.BIKE.id,
    /** Herkunft: app (aufgezeichnet), gpx (importiert), manual (von Hand). */
    @ColumnInfo(defaultValue = "app") val source: String = SOURCE_APP,
) {
    val sport get() = Sport.of(type)

    companion object {
        const val SOURCE_APP = "app"
        const val SOURCE_GPX = "gpx"
        const val SOURCE_MANUAL = "manual"
    }
}

@Entity(
    tableName = "points",
    foreignKeys = [ForeignKey(Tour::class, ["id"], ["tourId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("tourId")]
)
data class TrackPoint(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tourId: Long,
    val ts: Long,
    val lat: Double,
    val lon: Double,
    val alt: Double?,
    val speed: Float?,
    val acc: Float?,
)

@Dao
interface TourDao {
    @Insert suspend fun insert(t: Tour): Long
    @Update suspend fun update(t: Tour)
    @Delete suspend fun delete(t: Tour)
    @Insert suspend fun insertPoint(p: TrackPoint)

    @Query("SELECT * FROM tours WHERE endTs > 0 ORDER BY startTs DESC")
    fun finishedTours(): Flow<List<Tour>>

    @Query("SELECT * FROM tours WHERE endTs > 0 ORDER BY startTs DESC")
    suspend fun allFinished(): List<Tour>

    @Query("SELECT * FROM tours WHERE id = :id")
    fun tourFlow(id: Long): Flow<Tour?>

    @Query("SELECT * FROM tours WHERE id = :id")
    suspend fun tour(id: Long): Tour?

    @Query("SELECT COUNT(*) FROM tours WHERE clientId = :clientId")
    suspend fun countByClientId(clientId: String): Int

    /** Gleiche GPX-Datei, im Web importiert, hat die Kennung „<id>-<Benutzer-ID>“. */
    @Query("SELECT COUNT(*) FROM tours WHERE clientId = :clientId OR clientId LIKE :clientId || '-%'")
    suspend fun countGpxTwins(clientId: String): Int

    @Query("SELECT * FROM tours WHERE clientId = :clientId LIMIT 1")
    suspend fun byClientId(clientId: String): Tour?

    @Query("SELECT COUNT(*) FROM points WHERE tourId = :tourId")
    suspend fun pointCount(tourId: Long): Int

    @Query("DELETE FROM tours WHERE clientId = :clientId")
    suspend fun deleteByClientId(clientId: String)

    @Query("DELETE FROM tours WHERE uploaded = 1 AND endTs > 0")
    suspend fun deleteUploadedFinished()

    @Query("SELECT * FROM tours WHERE endTs = 0 LIMIT 1")
    suspend fun activeTour(): Tour?

    @Query("SELECT * FROM tours WHERE endTs > 0 AND uploaded = 0")
    suspend fun notUploaded(): List<Tour>

    @Query("SELECT * FROM points WHERE tourId = :tourId ORDER BY ts")
    suspend fun points(tourId: Long): List<TrackPoint>

    @Query("DELETE FROM points WHERE tourId = :tourId")
    suspend fun deletePoints(tourId: Long)

    @Insert suspend fun insertPoints(points: List<TrackPoint>)

    @Transaction
    suspend fun insertWithPoints(t: Tour, points: List<TrackPoint>): Long {
        val id = insert(t)
        insertPoints(points.map { it.copy(id = 0, tourId = id) })
        return id
    }

    @Transaction
    suspend fun replacePoints(tourId: Long, points: List<TrackPoint>) {
        deletePoints(tourId)
        insertPoints(points.map { it.copy(id = 0, tourId = tourId) })
    }
}

@Database(entities = [Tour::class, TrackPoint::class], version = 3, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun tours(): TourDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tours ADD COLUMN type TEXT NOT NULL DEFAULT 'bike'")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tours ADD COLUMN source TEXT NOT NULL DEFAULT 'app'")
            }
        }

        fun create(ctx: Context) = Room.databaseBuilder(ctx, AppDb::class.java, "radspur.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
            .build()
    }
}
