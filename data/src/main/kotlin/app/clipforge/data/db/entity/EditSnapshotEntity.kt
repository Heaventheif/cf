package app.clipforge.data.db.entity

import androidx.room.Entity
import app.clipforge.data.db.ProjectEntity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Undo/redo history row (DB v2). */
@Entity(
    tableName = "edit_snapshots",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["projectId"]),
        Index(value = ["projectId", "seq"]),
    ],
)
data class EditSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val snapshotId: Long = 0,
    val projectId: String,
    /** Monotonic per-project sequence (oldest = smallest). */
    val seq: Long,
    /** What the user did ("split", "transform", "volume", …) for the undo toast. */
    val actionLabel: String,
    /** FULL serialized project state at this chain point (ProjectSerialization JSON). */
    val layersJson: String,
    val createdAt: Long,
)
