package dev.ytlisten.extract

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * Health-ranked rotation over public API instances (Piped / Invidious).
 *  - The user override (if any) is tried first.
 *  - Instances that failed recently are skipped for a cool-down that grows with consecutive failures.
 *  - The last instance that worked is remembered across process restarts and tried first.
 *  - The live instance list is fetched at most once a day in the background and merged with the built-ins.
 */
class InstancePool(
    context: Context,
    private val kind: String,
    private val builtIns: List<String>,
    private val liveListFetcher: (suspend () -> List<String>)?,
) {
    private val prefs: SharedPreferences = context.getSharedPreferences("instances_$kind", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class Health(var failures: Int = 0, var cooldownUntil: Long = 0, var lastOkAt: Long = 0, var latencyMs: Long = 1500)
    private val health = ConcurrentHashMap<String, Health>()
    @Volatile private var liveList: List<String> = prefs.getString(KEY_LIVE, null)?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
    @Volatile private var refreshing = false

    private fun h(url: String) = health.getOrPut(url) { Health() }

    /** Instances in the order they should be tried. */
    fun ordered(override: String?): List<String> {
        maybeRefreshLiveList()
        val now = System.currentTimeMillis()
        val preferred = prefs.getString(KEY_LAST_OK, null)
        val all = LinkedHashSet<String>().apply {
            addAll(builtIns.map(::normalize))
            addAll(liveList.map(::normalize))
        }.toList()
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

    fun reportSuccess(url: String, latencyMs: Long) {
        val hh = h(url)
        hh.failures = 0
        hh.cooldownUntil = 0
        hh.lastOkAt = System.currentTimeMillis()
        hh.latencyMs = (hh.latencyMs + latencyMs) / 2
        prefs.edit().putString(KEY_LAST_OK, url).apply()
    }

    fun reportFailure(url: String) {
        val hh = h(url)
        hh.failures++
        val cooldown = (5 * 60_000L shl (hh.failures - 1).coerceAtMost(4)).coerceAtMost(60 * 60_000L)
        hh.cooldownUntil = System.currentTimeMillis() + cooldown
        if (prefs.getString(KEY_LAST_OK, null) == url) prefs.edit().remove(KEY_LAST_OK).apply()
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

    private fun maybeRefreshLiveList() {
        val fetcher = liveListFetcher ?: return
        val age = System.currentTimeMillis() - prefs.getLong(KEY_LIVE_AT, 0)
        if (age < 24 * 3600_000L || refreshing) return
        refreshing = true
        scope.launch {
            try {
                val list = withTimeout(15_000) { fetcher() }.map(::normalize).distinct()
                if (list.isNotEmpty()) {
                    liveList = list
                    prefs.edit().putString(KEY_LIVE, list.joinToString("\n")).putLong(KEY_LIVE_AT, System.currentTimeMillis()).apply()
                } else {
                    prefs.edit().putLong(KEY_LIVE_AT, System.currentTimeMillis() - 20 * 3600_000L).apply()
                }
            } catch (_: Throwable) {
                // Retry in ~4h.
                prefs.edit().putLong(KEY_LIVE_AT, System.currentTimeMillis() - 20 * 3600_000L).apply()
            } finally {
                refreshing = false
            }
        }
    }

    companion object {
        private const val KEY_LAST_OK = "last_ok"
        private const val KEY_LIVE = "live_list"
        private const val KEY_LIVE_AT = "live_list_at"

        fun normalize(url: String): String {
            var u = url.trim().trimEnd('/')
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
            return u
        }

        fun host(url: String) = url.removePrefix("https://").removePrefix("http://").substringBefore('/')
    }
}

class InstancesFailedException(message: String, cause: Throwable?) : java.io.IOException(message, cause)
