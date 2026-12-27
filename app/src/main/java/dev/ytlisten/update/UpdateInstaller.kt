package dev.ytlisten.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import dev.ytlisten.data.Engine
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.CoroutineContext

/** Hands a verified APK to the system installer through a [PackageInstaller] session. */
object UpdateInstaller {
    const val ACTION_INSTALL_RESULT = "dev.ytlisten.update.INSTALL_RESULT"

    /** Whether the user has allowed this app to install unknown apps. */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Launch from an activity so it receives the result when the user leaves the permission page. */
    fun permissionSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())

    internal suspend fun install(context: Context, apk: File, commit: (Int, () -> Unit) -> Unit) {
        val jobContext = currentCoroutineContext()
        jobContext.ensureActive()
        val installer = context.packageManager.packageInstaller
        // The manager has cancelled any previous attempt. Clean up sessions left by process death.
        installer.mySessions.filter { it.appPackageName == context.packageName }.forEach {
            abandon(context, it.sessionId)
        }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            setInstallReason(android.content.pm.PackageManager.INSTALL_REASON_USER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // We are the installer of record after the first self-update; the user still sees a confirmation otherwise.
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
            }
        }
        jobContext.ensureActive()
        val sessionId = installer.createSession(params)
        try {
            jobContext.ensureActive()
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        copyApk(input, out, jobContext)
                        session.fsync(out)
                    }
                }
                commit(sessionId) {
                    val intent = Intent(context, InstallResultReceiver::class.java)
                        .setAction(ACTION_INSTALL_RESULT)
                        .setPackage(context.packageName)
                        .putExtra(EXTRA_UPDATE_SESSION_ID, sessionId)
                    // Mutable: the installer fills in the status extras.
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                    val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                    session.commit(pending.intentSender)
                }
            }
        } catch (e: Throwable) {
            abandon(context, sessionId)
            throw e
        }
    }

    internal fun abandon(context: Context, sessionId: Int) {
        runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
    }

    internal const val EXTRA_UPDATE_SESSION_ID = "dev.ytlisten.update.SESSION_ID"
}

internal fun copyApk(input: InputStream, output: OutputStream, jobContext: CoroutineContext) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        jobContext.ensureActive()
        val count = input.read(buffer)
        jobContext.ensureActive()
        if (count < 0) return
        output.write(buffer, 0, count)
    }
}

/** Owned under the updater's work lock. Persist the session before asking Android to commit it. */
internal class ActiveInstallSession<T : Any>(
    private val read: () -> Int?,
    private val save: (Int?) -> Boolean,
    private val saveRequest: (Int, T?) -> Unit = { _, _ -> },
) {
    class Confirmation<T>(val sessionId: Int, val request: T)

    private val pending = MutableStateFlow<Confirmation<T>?>(null)
    val confirmations = pending.asStateFlow()

    fun commit(sessionId: Int, owner: CoroutineContext, commit: () -> Unit) {
        owner.ensureActive()
        try {
            check(save(sessionId)) { "Couldn't save the pending install." }
            owner.ensureActive()
            commit()
        } catch (e: Throwable) {
            clear()
            throw e
        }
    }

    fun clear(): Int? {
        pending.value = null
        return read()?.also { save(null) }
    }

    /** Restore once on process startup, without replacing a fresh callback or replaying a consumed one. */
    fun restore(readRequest: (Int) -> T?) {
        if (pending.value != null) return
        val sessionId = read() ?: return
        val request = readRequest(sessionId) ?: return
        pending.value = Confirmation(sessionId, request)
    }

    /** Android may send the request while Listen is in the background. Keep it until a visible activity resumes. */
    fun defer(sessionId: Int, request: T) {
        if (sessionId != read()) return
        saveRequest(sessionId, request)
        pending.value = Confirmation(sessionId, request)
    }

    fun launch(confirmation: Confirmation<T>, start: (T) -> Unit) {
        if (pending.value !== confirmation) return
        pending.value = null
        val id = confirmation.sessionId
        if (id != read()) return
        // Keep the durable copy until Android accepts the launch. A failed launch ends the session.
        start(confirmation.request)
        if (pending.value == null && id == read()) saveRequest(id, null)
    }

    /** A confirmation keeps the session active until a terminal result arrives. */
    fun receive(sessionId: Int, handle: () -> InstallOutcome?): InstallOutcome? {
        if (sessionId != read()) return null
        return handle()?.also { clear() }
    }
}

/** Route PackageInstaller results to the updater. Only a resumed activity opens the system prompt. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateInstaller.ACTION_INSTALL_RESULT) return
        val sessionId = intent.getIntExtra(UpdateInstaller.EXTRA_UPDATE_SESSION_ID, -1)
        if (sessionId == -1 || intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId) != sessionId) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val updates = Engine.get(context).updates
        val needsConfirmation = status == PackageInstaller.STATUS_PENDING_USER_ACTION
        if (needsConfirmation) {
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            if (confirm != null) {
                updates.deferConfirmation(sessionId, confirm)
                return
            }
        }
        updates.onInstallStatus(sessionId, needsConfirmation) {
            Log.i(TAG, "Install session=$sessionId status=$status message=$message")
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> InstallOutcome.Failed("The installer didn't open. Try again.")
                PackageInstaller.STATUS_SUCCESS -> InstallOutcome.Success
                PackageInstaller.STATUS_FAILURE_ABORTED -> InstallOutcome.Aborted
                else -> InstallOutcome.Failed(describe(status, message))
            }
        }
    }

    private fun describe(status: Int, message: String?): String = when (status) {
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "The install was blocked by the system."
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "The update conflicts with the installed app (different signature or a newer version)."
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "The update isn't compatible with this device."
        PackageInstaller.STATUS_FAILURE_INVALID -> "The downloaded APK is invalid."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage to install the update."
        else -> "The install failed" + (message?.let { ": $it" } ?: ".")
    }

    private companion object {
        const val TAG = "UpdateInstaller"
    }
}
