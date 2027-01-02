package app.clipforge.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.migration.Migration
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import app.clipforge.core.model.probe.ProbeResult

/** Room index of saved projects; JSON payloads live on the file system. */
@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val thumbnailPath: String?,
    val jsonPath: String,
    val schemaVersion: Int,
    // --- v2 (layer-level editing persistence) ---
    /** Project canvas width (px). */
    val width: Int = 1920,
    /** Project canvas height (px). */
    val height: Int = 1080,
    /** Timeline frame rate. */
    val fps: Double = 30.0,
    /** TOTAL timeline duration in ms (denormalized from the layers). */
    val durationMs: Long = 0L,
    /** Wall clock of the last MEANINGFUL edit (not every autosave). */
    val lastEditedAt: Long = 0L,
)

/** Media references with persistable permissions + probe info + status. */
@Entity(tableName = "media_refs", primaryKeys = ["projectId", "uri"])
data class MediaRefEntity(
    /** See [MediaRefDao.forProject]: one row per (project, uri) — the same media file may be referenced by MULTIPLE projects. */
    val uri: String,
    val projectId: String,
    /** True when the URI grant survives restarts (takePersistableUriPermission succeeded). */
    val persistedPermission: Boolean,
    val probeInfo: String?,   // JSON-encoded ProbeResult (filled from P0-3)
    val status: String,       // OK | MISSING | UNSUPPORTED
    val displayName: String?,
    val sizeBytes: Long?,
    val durationUs: Long?,
)

@Dao
interface ProjectDao {
    /**
     * @Upsert (INSERT, or UPDATE the existing row on conflict) — deliberately NOT
     * OnConflictStrategy.REPLACE: SQLite implements REPLACE as DELETE+INSERT, which fired
     * edit_snapshots' ON DELETE CASCADE and silently WIPED the persisted undo history on
     * every unchanged-revision re-save (e.g. the saveNow() at the start of an export).
     */
    @Upsert
    suspend fun upsert(project: ProjectEntity)

    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun get(id: String): ProjectEntity?

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE projects SET name = :name, updatedAt = :updatedAt WHERE id = :id")
    suspend fun rename(id: String, name: String, updatedAt: Long)

    // --- v2: canvas / duration / last-edit maintenance ---

    /** Canvas or fps change (project settings screen). */
    @Query(
        "UPDATE projects SET width = :width, height = :height, fps = :fps, " +
            "updatedAt = :updatedAt WHERE id = :id",
    )
    suspend fun updateCanvas(id: String, width: Int, height: Int, fps: Double, updatedAt: Long)

    /**
     * Cover thumbnail path, set ASYNCHRONOUSLY after the cover jpg is rendered off the save path.
     * The column exists since v1; no schema change. A null path clears it (cover
     * deleted/regenerating).
     */
    @Query("UPDATE projects SET thumbnailPath = :path WHERE id = :id")
    suspend fun updateThumbnail(id: String, path: String?)

    /** Recomputed after every structural edit (max layer endTimeMs). */
    @Query("UPDATE projects SET durationMs = :durationMs, lastEditedAt = :lastEditedAt WHERE id = :id")
    suspend fun updateDuration(id: String, durationMs: Long, lastEditedAt: Long)

    /** Live total duration for the editor header. */
    @Query("SELECT durationMs FROM projects WHERE id = :id")
    fun observeDuration(id: String): Flow<Long?>
}

@Dao
interface MediaRefDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(refs: List<MediaRefEntity>)

    /** Upsert one row (relink/import path: a single media reference changes). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(ref: MediaRefEntity)

    @Query("SELECT * FROM media_refs WHERE projectId = :projectId")
    suspend fun forProject(projectId: String): List<MediaRefEntity>

    @Query("DELETE FROM media_refs WHERE projectId = :projectId")
    suspend fun deleteForProject(projectId: String)

    /**
     * Delete exactly the listed URIs of one project. Chunk-safe: the caller batches the list
     * under the SQLite host-parameter limit. Used by the persist diff (removed sources only) —
     * [deleteExcept] cannot express "not in the union of >900 URIs" (each chunked call would
     * delete every OTHER chunk's rows), which used to wipe large media-reference sets.
     */
    @Query("DELETE FROM media_refs WHERE projectId = :projectId AND uri IN (:uris)")
    suspend fun deleteUris(projectId: String, uris: List<String>)

    /** Drop a project's stale references without deleting the rows that [keep] still lists. */
    @Query("DELETE FROM media_refs WHERE projectId = :projectId AND uri NOT IN (:keep)")
    suspend fun deleteExcept(projectId: String, keep: List<String>)
}

@Database(
    entities = [
        ProjectEntity::class,
        MediaRefEntity::class,
        app.clipforge.data.db.entity.EditSnapshotEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class ClipForgeDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun mediaRefDao(): MediaRefDao
    abstract fun undoHistoryDao(): UndoHistoryDao

    companion object {
        const val NAME = "clipforge.db"

        /**
         * The database constructor for the COMPOSITION ROOT (Phase 1.2): the app builds the ONE
         * instance and injects it — the process-global ClipForgeDatabaseProvider is gone.
         */
        fun build(context: Context): ClipForgeDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                ClipForgeDatabase::class.java,
                NAME,
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()

        /** v1 → v2: layer-level editing persistence. */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE projects ADD COLUMN width INTEGER NOT NULL DEFAULT 1920",
                )
                db.execSQL(
                    "ALTER TABLE projects ADD COLUMN height INTEGER NOT NULL DEFAULT 1080",
                )
                db.execSQL(
                    "ALTER TABLE projects ADD COLUMN fps REAL NOT NULL DEFAULT 30.0",
                )
                db.execSQL(
                    "ALTER TABLE projects ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE projects ADD COLUMN lastEditedAt INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `layers` (" +
                        "`id` TEXT NOT NULL, `projectId` TEXT NOT NULL, " +
                        "`type` TEXT NOT NULL, `mediaUri` TEXT, `displayName` TEXT, " +
                        "`startTimeMs` INTEGER NOT NULL, `endTimeMs` INTEGER NOT NULL, " +
                        "`trimStartMs` INTEGER NOT NULL, `trimEndMs` INTEGER NOT NULL, " +
                        "`zIndex` INTEGER NOT NULL, `posX` REAL NOT NULL, `posY` REAL NOT NULL, " +
                        "`scaleX` REAL NOT NULL, `scaleY` REAL NOT NULL, " +
                        "`rotation` REAL NOT NULL, `opacity` REAL NOT NULL, " +
                        "`settings` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`), " +
                        "FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) " +
                        "ON UPDATE CASCADE ON DELETE CASCADE" +
                        ")",
                )
                // Indices are SEPARATE statements in raw SQLite (Room's schema JSON lists them inside the
                // table block, but execSQL must run each CREATE INDEX on its own).
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_layers_projectId` ON `layers`(`projectId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_layers_projectId_zIndex` " +
                        "ON `layers`(`projectId`, `zIndex`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `edit_snapshots` (" +
                        "`snapshotId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`projectId` TEXT NOT NULL, `seq` INTEGER NOT NULL, " +
                        "`actionLabel` TEXT NOT NULL, `layersJson` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) " +
                        "ON UPDATE CASCADE ON DELETE CASCADE" +
                        ")",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_edit_snapshots_projectId` " +
                        "ON `edit_snapshots`(`projectId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_edit_snapshots_projectId_seq` " +
                        "ON `edit_snapshots`(`projectId`, `seq`)",
                )
            }
        }

        /**
         * v2 → v3: the unused layer mirror is RETIRED. A leftover-table drop is safe for every
         * install: the table was never authoritative.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `layers`")
            }
        }

        /**
         * v3 → v4: media_refs' primary key moves from `uri` to (`projectId`,`uri`). The old key
         * could hold ONE row per media URI, so the same file referenced by two projects overwrote
         * the first project's row (the reference silently "moved" projects). The composite key
         * stores one row per (project, uri); existing rows are copied AS-IS — no data loss, and
         * v3 rows already carried a projectId so every surviving row stays valid.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `_new_media_refs` (" +
                        "`uri` TEXT NOT NULL, `projectId` TEXT NOT NULL, " +
                        "`persistedPermission` INTEGER NOT NULL, `probeInfo` TEXT, " +
                        "`status` TEXT NOT NULL, `displayName` TEXT, " +
                        "`sizeBytes` INTEGER, `durationUs` INTEGER, " +
                        "PRIMARY KEY(`projectId`, `uri`))",
                )
                db.execSQL(
                    "INSERT INTO `_new_media_refs` (`uri`,`projectId`,`persistedPermission`," +
                        "`probeInfo`,`status`,`displayName`,`sizeBytes`,`durationUs`) " +
                        "SELECT `uri`,`projectId`,`persistedPermission`,`probeInfo`,`status`," +
                        "`displayName`,`sizeBytes`,`durationUs` FROM `media_refs`",
                )
                db.execSQL("DROP TABLE `media_refs`")
                db.execSQL("ALTER TABLE `_new_media_refs` RENAME TO `media_refs`")
            }
        }
    }
}
