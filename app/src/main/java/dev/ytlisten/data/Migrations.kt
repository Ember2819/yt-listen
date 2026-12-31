package dev.ytlisten.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.ytlisten.extract.NavidromeAccount

/**
 * Older server IDs omitted their account. A library can hold songs from multiple sign-ins.
 * Preserve IDs (including all playlist, download and queue references) and use the old cover
 * only to recover each row's account. The signed URL is removed in the same transaction.
 */
internal object Migration2To3 : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE tracks ADD COLUMN legacyServerOrigin TEXT")
        db.execSQL("ALTER TABLE tracks ADD COLUMN legacyMatchKey TEXT")
        // Page by primary key so large collections never hold all the cover URLs at once.
        data class Song(val id: String, val cover: String?, val title: String, val addedAt: Long)
        var after = ""
        db.compileStatement(
            "UPDATE tracks SET legacyServerOrigin = ?, legacyMatchKey = ?, thumbnailUrl = NULL WHERE id = ?",
        ).use { update ->
            while (true) {
                val rows = db.query(
                    "SELECT id, thumbnailUrl, title, addedAt FROM tracks WHERE id GLOB 'nd.*' AND id > ? ORDER BY id LIMIT 250",
                    arrayOf(after),
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(Song(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getLong(3)))
                        }
                    }
                }
                if (rows.isEmpty()) break
                for ((id, cover, title, addedAt) in rows) {
                    val origin = cover?.let { NavidromeAccount.originFromCover(it) }
                    if (origin == null) update.bindNull(1) else update.bindString(1, origin)
                    update.bindString(2, LibraryBackup.legacyMatchKey(id, title, addedAt))
                    update.bindString(3, id)
                    update.executeUpdateDelete()
                }
                after = rows.last().id
            }
        }
    }
}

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
 * Keep all released schemas unchanged. Pin the new identity hash in MigrationsTest before release.
 */
val MIGRATIONS: Array<Migration> = arrayOf(Migration2To3, Migration3To4)

/** Steps covered by `@Database(autoMigrations = ...)`; listed here so the coverage test can see them. */
val AUTO_MIGRATIONS: List<Pair<Int, Int>> = listOf(
    1 to 2, // listening table (listening stats)
)

/** Add sync state without changing the keys used by the queue, downloads or playlists. */
internal object Migration3To4 : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE playlists ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
        // Process each timestamp together to assign ordinals without retaining the entire library.
        var previousTime: Long? = null
        var ordinal = 0
        db.query("SELECT id, createdAt FROM playlists ORDER BY createdAt, id").use { rows ->
            db.compileStatement("UPDATE playlists SET syncId = ? WHERE id = ?").use { update ->
                while (rows.moveToNext()) {
                    val time = rows.getLong(1)
                    if (time != previousTime) ordinal = 0
                    previousTime = time
                    update.bindString(1, legacyListId(time, ordinal++))
                    update.bindLong(2, rows.getLong(0))
                    update.executeUpdateDelete()
                }
            }
        }
        db.execSQL("""CREATE TABLE IF NOT EXISTS sync_marks (field TEXT NOT NULL, id TEXT NOT NULL,
            member TEXT NOT NULL, stamp TEXT NOT NULL, PRIMARY KEY(field, id, member))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_sync_marks_stamp ON sync_marks(stamp)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS contributions (id TEXT NOT NULL, day INTEGER NOT NULL,
            writer TEXT NOT NULL, plays INTEGER NOT NULL, ms INTEGER NOT NULL, PRIMARY KEY(id, day, writer))""")
    }
}
