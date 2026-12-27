package dev.ytlisten.download

import dev.ytlisten.extract.await
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Response

/** Cancels socket reads promptly and waits for the reader to close the response before returning. */
internal suspend fun <T> Call.useDownloadResponse(read: suspend (Response) -> T): T = coroutineScope {
    suspendCancellableCoroutine { continuation ->
        // The caller stays suspended so cancellation can stop the call while the child is blocked in a read.
        continuation.invokeOnCancellation { runCatching { cancel() } }
        launch {
            continuation.resumeWith(runCatching { await().use { read(it) } })
        }
    }
}
