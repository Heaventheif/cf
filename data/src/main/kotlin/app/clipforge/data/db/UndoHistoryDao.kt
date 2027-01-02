package app.clipforge.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import app.clipforge.data.db.entity.EditSnapshotEntity
import kotlinx.coroutines.flow.Flow

/** Undo/redo history DAO (DB v2). */
@Dao
interface UndoHistoryDao {

    @Insert
    suspend fun insert(snapshot: EditSnapshotEntity): Long

    /** Newest first (undo pops from the head). */
    @Query(
        "SELECT * FROM edit_snapshots WHERE projectId = :projectId " +
            "ORDER BY seq DESC LIMIT :limit",
    )
    suspend fun newest(projectId: String, limit: Int): List<EditSnapshotEntity>

    /** Live size for the UI (e.g. enable/disable the undo button). */
    @Query("SELECT COUNT(*) FROM edit_snapshots WHERE projectId = :projectId")
    fun observeCount(projectId: String): Flow<Int>

    /** Next per-project sequence number (max(seq)+1, 1 when empty). */
    @Query("SELECT COALESCE(MAX(seq), 0) + 1 FROM edit_snapshots WHERE projectId = :projectId")
    suspend fun nextSeq(projectId: String): Long

    /**
     * Keep only the newest [keep] snapshots per project — the storage bounding rule. Called after
     * every insert by the repository (one statement, no loop).
     */
    @Query(
        "DELETE FROM edit_snapshots WHERE projectId = :projectId AND snapshotId NOT IN " +
            "(SELECT snapshotId FROM edit_snapshots WHERE projectId = :projectId " +
            "ORDER BY seq DESC LIMIT :keep)",
    )
    suspend fun pruneOlderThan(projectId: String, keep: Int)

    /** Undo consumption: drop snapshots NEWER than seq (the redo tail). */
    @Query(
        "DELETE FROM edit_snapshots WHERE projectId = :projectId AND seq > :seq",
    )
    suspend fun deleteAfter(projectId: String, seq: Long)

    @Query("DELETE FROM edit_snapshots WHERE projectId = :projectId")
    suspend fun clearForProject(projectId: String)
}
