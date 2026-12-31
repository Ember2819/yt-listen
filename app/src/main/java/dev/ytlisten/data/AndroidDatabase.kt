package dev.ytlisten.data

import android.content.Context
import androidx.room.Room

fun AppDatabase.Companion.build(context: Context): AppDatabase =
    Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "ytlisten.db")
        .addMigrations(*MIGRATIONS)
        .build()
