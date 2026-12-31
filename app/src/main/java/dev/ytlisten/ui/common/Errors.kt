package dev.ytlisten.ui.common

import dev.ytlisten.extract.XException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException

fun friendlyError(error: Throwable): String = when (error) {
    is UnknownHostException -> "You seem to be offline. Check the connection and try again."
    is SocketTimeoutException -> "The request took too long. Try again."
    is XException -> error.message.orEmpty()
    is IOException -> "Couldn't reach YouTube. Check the connection and try again."
    else -> "Every source failed to answer. Try again in a moment."
}

/** Like [runCatching], but never swallows coroutine cancellation. */
suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
