package dev.ytlisten.extract

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.ytlisten.platform.AppLog
import dev.ytlisten.platform.PlatformContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Health-ranked rotation over public API instances (Piped / Invidious).
 *  - The user override (if any) is tried first.
 *  - Instances that failed recently are skipped for a cool-down that grows with consecutive failures.
 *  - The last instance that worked is remembered across process restarts and tried first.
 *  - The live instance list is fetched at most once a day in the background and merged with the built-ins.
 */
class InstancePool(
    context: PlatformContext,
    kind: String,
    private val builtIns: List<String>,
    private val liveListFetcher: (suspend () -> List<String>)?,
) {
    private val preferences = extractorPreferences(context, "instances_$kind")
    private val store = preferences.store

    private data class Health(val failures: Int = 0, val cooldownUntil: Long = 0, val lastOkAt: Long = 0, val latencyMs: Long = 1500)
    private val health = ConcurrentHashMap<String, Health>()
    private val refreshing = AtomicBoolean()

    private suspend fun readPreferences(): Preferences = try {
        store.data.first()
    } catch (_: IOException) {
        emptyPreferences()
    }

    private suspend fun editPreferences(update: (MutablePreferences) -> Unit) {
        try {
            store.edit { update(it) }
        } catch (_: IOException) {
            AppLog.w("InstancePool", "Couldn't save instance preferences")
        }
    }

    /** Instances in the order they should be tried. */
    suspend fun ordered(override: String?): List<String> {
        val prefs = readPreferences()
        maybeRefreshLiveList(prefs[KEY_LIVE_AT] ?: 0)
        val now = System.currentTimeMillis()
        val preferred = prefs[KEY_LAST_OK]
        val liveList = prefs[KEY_LIVE].orEmpty().lineSequence().filter { it.isNotBlank() }
        val all = LinkedHashSet<String>().apply {
            addAll(builtIns.map(::normalize))
            addAll(liveList.map(::normalize))
        }
        // Sort against a stable health snapshot when multiple requests finish together.
        val ranked = all.associateWith { health[it] ?: Health() }
        fun h(url: String) = ranked.getValue(url)
        val (cool, ready) = all.partition { h(it).cooldownUntil > now }
        val readySorted = ready.sortedWith(
            compareByDescending<String> { it == preferred }
                .thenByDescending { h(it).lastOkAt > 0 }
                .thenBy { h(it).failures }
                .thenBy { h(it).latencyMs }
                .thenBy { builtIns.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } },
        )
        val result = ArrayList<String>()
        override?.trim()?.takeIf { it.isNotEmpty() }?.let { result += normalize(it) }
        result += readySorted
        result += cool.sortedBy { h(it).cooldownUntil } // last resort: all cooling down
        return result.distinct()
    }

    suspend fun reportSuccess(url: String, latencyMs: Long) {
        health.compute(url) { _, old ->
            Health(lastOkAt = System.currentTimeMillis(), latencyMs = ((old?.latencyMs ?: 1500) + latencyMs) / 2)
        }
        editPreferences { it[KEY_LAST_OK] = url }
    }

    suspend fun reportFailure(url: String) {
        health.compute(url) { _, previous ->
            val old = previous ?: Health()
            val failures = (old.failures + 1).coerceAtMost(5)
            val cooldown = (5 * 60_000L shl (failures - 1)).coerceAtMost(60 * 60_000L)
            old.copy(failures = failures, cooldownUntil = System.currentTimeMillis() + cooldown)
        }
        editPreferences { if (it[KEY_LAST_OK] == url) it.remove(KEY_LAST_OK) }
    }

    /**
     * Runs [block] against instances in health order until one succeeds or [maxAttempts] have been tried.
     * Each attempt is bounded by [perInstanceTimeoutMs].
     */
    suspend fun <T> withInstance(
        override: String?,
        maxAttempts: Int = 4,
        perInstanceTimeoutMs: Long = 9_000,
        block: suspend (baseUrl: String) -> T,
    ): Pair<T, String> {
        val errors = ArrayList<String>()
        var last: Throwable? = null
        for (base in ordered(override).take(maxAttempts)) {
            val start = System.currentTimeMillis()
            try {
                val r = withTimeout(perInstanceTimeoutMs) { block(base) }
                reportSuccess(base, System.currentTimeMillis() - start)
                return r to base
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                currentCoroutineContext().ensureActive() // the caller ran out of time, which says nothing about this instance
                reportFailure(base); last = e; errors += "${host(base)}: timeout"
            } catch (e: Throwable) {
                reportFailure(base); last = e; errors += "${host(base)}: ${ErrorText.short(e)}"
            }
        }
        throw InstancesFailedException(errors.joinToString("; ").ifEmpty { "no instances available" }, last)
    }

    private fun maybeRefreshLiveList(lastRefresh: Long) {
        val fetcher = liveListFetcher ?: return
        if (System.currentTimeMillis() - lastRefresh < REFRESH_INTERVAL_MS || !refreshing.compareAndSet(false, true)) return
        preferences.scope.launch {
            try {
                val latest = readPreferences()[KEY_LIVE_AT] ?: 0L
                if (System.currentTimeMillis() - latest < REFRESH_INTERVAL_MS) return@launch
                val list = try {
                    withTimeoutOrNull(15_000) { fetcher() }.orEmpty().map(::normalize).distinct()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                editPreferences { prefs ->
                    val now = System.currentTimeMillis()
                    if (list.isNotEmpty()) {
                        prefs[KEY_LIVE] = list.joinToString("\n")
                        prefs[KEY_LIVE_AT] = now
                    } else {
                        // Retry in about four hours.
                        prefs[KEY_LIVE_AT] = now - 20 * 3600_000L
                    }
                }
            } finally {
                refreshing.set(false)
            }
        }
    }

    companion object {
        private val KEY_LAST_OK = stringPreferencesKey("last_ok")
        private val KEY_LIVE = stringPreferencesKey("live_list")
        private val KEY_LIVE_AT = longPreferencesKey("live_list_at")
        private const val REFRESH_INTERVAL_MS = 24 * 3600_000L

        fun normalize(url: String): String {
            var u = url.trim().trimEnd('/')
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
            return u
        }

        fun host(url: String) = url.removePrefix("https://").removePrefix("http://").substringBefore('/')
    }
}

class InstancesFailedException(message: String, cause: Throwable?) : java.io.IOException(message, cause)
