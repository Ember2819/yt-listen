package dev.ytlisten.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore

internal val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    // A corrupt file must never crash the app; fall back to defaults.
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
internal val Context.playbackStore: DataStore<Preferences> by preferencesDataStore(
    name = "playback_state",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
