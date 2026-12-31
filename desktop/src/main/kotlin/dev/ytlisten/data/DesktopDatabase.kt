package dev.ytlisten.data

import androidx.room.Room
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import java.io.File

internal fun openDatabase(directory: File): AppDatabase =
    Room.databaseBuilder<AppDatabase>(name = File(directory, "ytlisten.db").absolutePath)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()

internal suspend fun <T> AppDatabase.withTransaction(block: suspend () -> T): T =
    useWriterConnection { writer -> writer.immediateTransaction { block() } }
