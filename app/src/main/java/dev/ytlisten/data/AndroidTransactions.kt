package dev.ytlisten.data

import androidx.room.withTransaction as roomTransaction

internal suspend fun <T> AppDatabase.withTransaction(block: suspend () -> T): T =
    roomTransaction(block)
