package dev.ytlisten.extract

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Shared HTTP plumbing. No personal data is ever sent; User-Agents are generic browser strings. */
object Http {
    /** Generic desktop Firefox UA — the same one NewPipe uses for YouTube web requests. */
    const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }

    /** Client for API backends (Piped / Invidious): tighter timeouts so dead instances fail fast. */
    val apiClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /** Client for bulk audio downloads: no overall call timeout (chunks can be large), generous read timeout. */
    val downloadClient: OkHttpClient by lazy {
        client.newBuilder()
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
    }
}

class HttpStatusException(val code: Int, val url: String, message: String = "HTTP $code") : IOException(message)

/** Executes the call asynchronously, cancelling the HTTP call if the coroutine is cancelled. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, r, _ -> r.close() }
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

/** GETs [url] and parses JSON. Throws [HttpStatusException] on non-2xx. */
suspend fun OkHttpClient.getJson(url: String, headers: Map<String, String> = emptyMap()): JsonElement {
    val req = Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA).header("Accept", "application/json")
        .apply { headers.forEach { (k, v) -> header(k, v) } }
        .build()
    val resp = newCall(req).await()
    return resp.use {
        if (!it.isSuccessful) throw HttpStatusException(it.code, url)
        val body = withContext(Dispatchers.IO) { it.body?.string() } ?: throw IOException("Empty response")
        try {
            Http.json.parseToJsonElement(body)
        } catch (e: Exception) {
            throw IOException("Invalid JSON response", e)
        }
    }
}

// ---- Lenient JSON accessors -------------------------------------------------------------

fun JsonElement?.obj(): JsonObject? = this as? JsonObject
fun JsonElement?.arr(): JsonArray? = this as? JsonArray
fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf { it.isNotBlank() }

fun JsonObject.long(key: String): Long? {
    val p = this[key] as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return p.longOrNull ?: p.doubleOrNull?.toLong() ?: p.contentOrNull?.trim()?.toLongOrNull()
}

fun JsonObject.bool(key: String): Boolean? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.booleanOrNull ?: p.contentOrNull?.toBooleanStrictOrNull()
}

fun JsonObject.objAt(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.arrAt(key: String): JsonArray? = this[key] as? JsonArray
