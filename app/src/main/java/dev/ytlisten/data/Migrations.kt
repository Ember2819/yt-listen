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
const val DB_VERSION = 2

/** Hand-written migrations, registered with `addMigrations`. */
val MIGRATIONS: Array<Migration> = arrayOf()

/** Steps covered by `@Database(autoMigrations = ...)`; listed here so the coverage test can see them. */
val AUTO_MIGRATIONS: List<Pair<Int, Int>> = listOf(
    1 to 2, // listening table (listening stats)
)
