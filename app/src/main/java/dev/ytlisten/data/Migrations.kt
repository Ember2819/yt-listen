package dev.ytlisten.data

import androidx.room.migration.Migration

/**
 * Database schema history. The library must survive every app update, so there is NO destructive
 * fallback: a version bump without a migration path fails loudly (in the unit test below and at first
 * open) instead of silently wiping the user's tracks, playlists and downloads.
 *
 * To change the schema:
 *  1. Edit the entities and bump [DB_VERSION] (e.g. 1 -> 2). Build once: Room exports
 *     `app/schemas/dev.ytlisten.data.AppDatabase/2.json` (commit it — it's the migration baseline).
 *  2. Add the step, either
 *     - automatically, for added tables/columns (with defaults) and renames/deletes described by a spec:
 *       `@Database(autoMigrations = [AutoMigration(from = 1, to = 2)])` on [AppDatabase] and add
 *       `1 to 2` to [AUTO_MIGRATIONS]; or
 *     - by hand: add `object Migration1To2 : Migration(1, 2) { override fun migrate(db: SupportSQLiteDatabase) {...} }`
 *       to [MIGRATIONS].
 *  3. `./gradlew :app:testDebugUnitTest` — MigrationsTest checks every step from 1 to [DB_VERSION] is covered
 *     and every schema file exists.
 *
 * Version 1 is the first shipped schema (baseline); never edit 1.json.
 */
const val DB_VERSION = 3

/** Hand-written migrations, registered with `addMigrations`. */
val MIGRATIONS: Array<Migration> = arrayOf(Migration2To3)

/** Steps covered by `@Database(autoMigrations = ...)`; listed here so the coverage test can see them. */
val AUTO_MIGRATIONS: List<Pair<Int, Int>> = listOf(
    1 to 2, // listening table (listening stats)
)

/** Same creation time and ordinal on two copies of a library give the same initial playlist identity. */
internal fun legacyListId(createdAt: Long, ordinal: Int) =
    java.util.UUID.nameUUIDFromBytes("listen:$createdAt:$ordinal".toByteArray()).toString()

object Migration2To3 : Migration(2, 3) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE playlists ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
        val counts = mutableMapOf<Long, Int>()
        db.query("SELECT id, createdAt FROM playlists ORDER BY id").use { rows ->
            while (rows.moveToNext()) {
                val time = rows.getLong(1)
                val ordinal = counts.getOrDefault(time, 0)
                counts[time] = ordinal + 1
                db.execSQL("UPDATE playlists SET syncId = ? WHERE id = ?", arrayOf<Any>(legacyListId(time, ordinal), rows.getLong(0)))
            }
        }
        db.execSQL("""CREATE TABLE sync_marks (field TEXT NOT NULL, id TEXT NOT NULL, member TEXT NOT NULL,
            stamp TEXT NOT NULL, PRIMARY KEY(field, id, member))""")
        db.execSQL("CREATE INDEX index_sync_marks_stamp ON sync_marks(stamp)")
        db.execSQL("""CREATE TABLE contributions (id TEXT NOT NULL, day INTEGER NOT NULL, writer TEXT NOT NULL,
            plays INTEGER NOT NULL, ms INTEGER NOT NULL, PRIMARY KEY(id, day, writer))""")
    }
}
