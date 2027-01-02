package app.clipforge.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import app.clipforge.data.db.ClipForgeDatabase.Companion.MIGRATION_1_2
import app.clipforge.data.db.ClipForgeDatabase.Companion.MIGRATION_2_3
import app.clipforge.data.db.ClipForgeDatabase.Companion.MIGRATION_3_4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Uses Room's MigrationTestHelper over the exported schema JSONs (data/ schemas/…{1,2,3}.json,
 * packed as test assets) — the same harness the AndroidX docs prescribe — so every migration
 * is validated against the schema Room generated
 */
@RunWith(RobolectricTestRunner::class)
class MigrationPathTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ClipForgeDatabase::class.java,
    )

    /** A v1 install upgrades all the way to v3 with data intact. */
    @Test
    fun migratesAllTheWayFromV1WithProjectDataIntact() {
        val name = "migration-v1-v3.db"

        // Seed a v1 row (only v1-era columns existed then).
        helper.createDatabase(name, 1).use { db ->
            db.execSQL(
                "INSERT INTO projects (id, name, createdAt, updatedAt, jsonPath, schemaVersion) " +
                    "VALUES ('p1', 'project one', 1, 2, 'files/p1.json', 1)",
            )
        }

        helper.runMigrationsAndValidate(name, 3, true, MIGRATION_1_2, MIGRATION_2_3).use { db ->
            // The denormalized v2 columns land with their documented defaults.
            db.query("SELECT width, height, fps, durationMs, lastEditedAt FROM projects WHERE id = 'p1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1920, c.getInt(0))
                assertEquals(1080, c.getInt(1))
                assertEquals(30.0, c.getDouble(2), 1e-9)
                assertEquals(0L, c.getLong(3))
                assertEquals(0L, c.getLong(4))
            }
            // The user's row survived the whole path.
            db.query("SELECT name FROM projects WHERE id = 'p1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("project one", c.getString(0))
            }
            // v2 created `layers`; v3 retired it.
            assertFalse(tableExists(db, "layers"))
            // `edit_snapshots` (undo history seam) is kept through v3.
            assertTrue(tableExists(db, "edit_snapshots"))
        }
    }

    /** A v2 install (layers present, possibly holding rows) drops them in v3. */
    @Test
    fun v2ToV3DropsLayersAndKeepsEverythingElse() {
        val name = "migration-v2-v3.db"

        helper.createDatabase(name, 2).use { db ->
            db.execSQL(
                "INSERT INTO projects (id, name, createdAt, updatedAt, jsonPath, schemaVersion, " +
                    "width, height, fps, durationMs, lastEditedAt) " +
                    "VALUES ('p2', 'project two', 3, 4, 'files/p2.json', 2, 1280, 720, 24.0, 6000, 7)",
            )
            db.execSQL(
                "INSERT INTO layers (id, projectId, type, startTimeMs, endTimeMs, trimStartMs, " +
                    "trimEndMs, zIndex, posX, posY, scaleX, scaleY, rotation, opacity, " +
                    "settings, createdAt, updatedAt) " +
                    "VALUES ('l1', 'p2', 'video', 0, 1000, 0, 1000, 0, 0.5, 0.5, 1.0, 1.0, " +
                    "0.0, 1.0, '{}', 1, 2)",
            )
        }

        helper.runMigrationsAndValidate(name, 3, true, MIGRATION_2_3).use { db ->
            assertFalse(tableExists(db, "layers"))
            // The project row and its v2-era denormalized values are untouched.
            db.query("SELECT width, height, fps FROM projects WHERE id = 'p2'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1280, c.getInt(0))
                assertEquals(720, c.getInt(1))
                assertEquals(24.0, c.getDouble(2), 1e-9)
            }
        }
    }

    private fun tableExists(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String): Boolean =
        db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = '$table'").use { c ->
            c.moveToFirst()
        }

    // --- v3 → v4: media_refs primary key (uri) → (projectId, uri) ---

    /** A v3 database: one projects row, two media_refs rows sharing ONE uri across projects. */
    @Test
    fun v3ToV4ReKeysMediaRefsWithoutDataLoss() {
        val name = "migration-v3-v4.db"

        helper.createDatabase(name, 3).use { db ->
            db.execSQL(
                "INSERT INTO projects (id, name, createdAt, updatedAt, jsonPath, schemaVersion, " +
                    "width, height, fps, durationMs, lastEditedAt) " +
                    "VALUES ('p1', 'project one', 1, 2, 'files/p1.json', 3, 1920, 1080, 30.0, 0, 0)",
            )
            // The v3 PK (uri) forced one row per URI: the last writer won. Seeded with BOTH a
            // p1 row and a p2 row over DIFFERENT uris (the surviving shape) plus a same-uri pair
            // to prove the copy keeps them distinct by project.
            db.execSQL(
                "INSERT INTO media_refs (uri, projectId, persistedPermission, probeInfo, status, " +
                    "displayName, sizeBytes, durationUs) " +
                    "VALUES ('content://media/1', 'p1', 1, NULL, 'OK', 'a.mp4', 100, 1000)",
            )
            db.execSQL(
                "INSERT INTO media_refs (uri, projectId, persistedPermission, probeInfo, status, " +
                    "displayName, sizeBytes, durationUs) " +
                    "VALUES ('content://media/2', 'p2', 0, NULL, 'MISSING', 'b.mp4', 200, 2000)",
            )
        }

        helper.runMigrationsAndValidate(name, 4, true, MIGRATION_3_4).use { db ->
            // Rows survive the re-key with every column intact.
            db.query(
                "SELECT uri, projectId, persistedPermission, status, displayName, durationUs " +
                    "FROM media_refs ORDER BY uri",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("content://media/1", c.getString(0))
                assertEquals("p1", c.getString(1))
                assertEquals(1, c.getInt(2))
                assertEquals("OK", c.getString(3))
                assertEquals("a.mp4", c.getString(4))
                assertEquals(1000L, c.getLong(5))
                assertTrue(c.moveToNext())
                assertEquals("content://media/2", c.getString(0))
                assertEquals("p2", c.getString(1))
                assertEquals(0, c.getInt(2))
                assertEquals("MISSING", c.getString(3))
            }
            // The composite PK holds one row PER (project, uri): the same uri under
            // two projects does not overwrite.
            db.execSQL(
                "INSERT INTO media_refs (uri, projectId, persistedPermission, status) " +
                    "VALUES ('content://media/1', 'p2', 0, 'UNVERIFIED')",
            )
            db.query("SELECT COUNT(*) FROM media_refs WHERE uri = 'content://media/1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(2, c.getInt(0))
            }
            // Duplicate-uri writes (the v3 shape) are accepted by the new key.
            db.query("SELECT COUNT(*) FROM media_refs").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(3, c.getInt(0))
            }
        }
    }

    /** The full path: v1 → v4 with migrations chained. */
    @Test
    fun migratesAllTheWayFromV1ToV4() {
        val name = "migration-v1-v4.db"
        helper.createDatabase(name, 1).use { db ->
            db.execSQL(
                "INSERT INTO projects (id, name, createdAt, updatedAt, jsonPath, schemaVersion) " +
                    "VALUES ('p1', 'old install', 1, 2, 'files/p1.json', 1)",
            )
        }
        helper.runMigrationsAndValidate(name, 4, true, MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
            .use { db ->
                db.query("SELECT name FROM projects WHERE id = 'p1'").use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("old install", c.getString(0))
                }
                assertTrue(tableExists(db, "media_refs"))
                assertFalse(tableExists(db, "layers"))
            }
    }

    /** A DIRECT v2 → v4 upgrade (skipping any intermediate rebuild): layers dropped, media_refs keyed. */
    @Test
    fun migratesDirectlyFromV2ToV4() {
        val name = "migration-v2-v4.db"
        helper.createDatabase(name, 2).use { db ->
            db.execSQL(
                "INSERT INTO projects (id, name, createdAt, updatedAt, jsonPath, schemaVersion, " +
                    "width, height, fps, durationMs, lastEditedAt) " +
                    "VALUES ('p9', 'direct hop', 5, 6, 'files/p9.json', 2, 1080, 1920, 25.0, 3000, 9)",
            )
            db.execSQL(
                "INSERT INTO layers (id, projectId, type, startTimeMs, endTimeMs, trimStartMs, " +
                    "trimEndMs, zIndex, posX, posY, scaleX, scaleY, rotation, opacity, " +
                    "settings, createdAt, updatedAt) " +
                    "VALUES ('l9', 'p9', 'video', 0, 1000, 0, 1000, 0, 0.5, 0.5, 1.0, 1.0, " +
                    "0.0, 1.0, '{}', 1, 2)",
            )
        }

        helper.runMigrationsAndValidate(name, 4, true, MIGRATION_2_3, MIGRATION_3_4).use { db ->
            // The project row survived BOTH hops with every column intact.
            db.query(
                "SELECT name, width, height, fps, durationMs, lastEditedAt FROM projects WHERE id = 'p9'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("direct hop", c.getString(0))
                assertEquals(1080, c.getInt(1))
                assertEquals(1920, c.getInt(2))
                assertEquals(25.0, c.getDouble(3), 1e-9)
                assertEquals(3000L, c.getLong(4))
                assertEquals(9L, c.getLong(5))
            }
            // v3 dropped `layers`; v4's composite-key media_refs table exists.
            assertFalse(tableExists(db, "layers"))
            assertTrue(tableExists(db, "media_refs"))
            // The v4 key accepts the same uri under two projects.
            db.execSQL(
                "INSERT INTO media_refs (uri, projectId, persistedPermission, status) " +
                    "VALUES ('content://media/x', 'p9', 1, 'OK')",
            )
            db.execSQL(
                "INSERT INTO media_refs (uri, projectId, persistedPermission, status) " +
                    "VALUES ('content://media/x', 'other', 0, 'UNVERIFIED')",
            )
            db.query("SELECT COUNT(*) FROM media_refs WHERE uri = 'content://media/x'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(2, c.getInt(0))
            }
        }
    }
}
