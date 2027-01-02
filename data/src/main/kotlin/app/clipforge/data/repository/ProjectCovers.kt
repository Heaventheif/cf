package app.clipforge.data.repository

import app.clipforge.data.storage.AtomicProjectStore
import java.io.File

/** Pure path logic for project cover thumbnails. */
object ProjectCovers {

    /** Same directory AtomicProjectStore owns; the jpg extension separates us. */
    const val DIR_NAME = "projects"

    /** Cover width in px. Height follows the source aspect ratio. */
    const val WIDTH_PX = 320

    const val EXTENSION = "jpg"

    fun coversDir(filesDir: File): File = File(filesDir, DIR_NAME)

    /** The cover of [projectId]; an id that could not name a store file is refused, not turned into a path. */
    fun coverFile(coversDir: File, projectId: String): File {
        require(AtomicProjectStore.isSafeProjectId(projectId)) { "Unsafe project id." }
        return File(coversDir, "$projectId.$EXTENSION")
    }
}
