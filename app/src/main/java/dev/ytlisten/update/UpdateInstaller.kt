package dev.ytlisten.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.IntentCompat
import dev.ytlisten.data.Engine
import java.io.File

/** Hands a verified APK to the system installer through a [PackageInstaller] session. */
object UpdateInstaller {
    const val ACTION_INSTALL_RESULT = "dev.ytlisten.update.INSTALL_RESULT"

    /** Whether the user has allowed this app to install unknown apps. */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Opens the system "Install unknown apps" page for this app. */
    fun permissionSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun install(context: Context, apk: File, versionName: String) {
        val installer = context.packageManager.packageInstaller
        // Abandon sessions left over from an earlier attempt.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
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
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        input.copyTo(out, 64 * 1024)
                        session.fsync(out)
                    }
                }
                val intent = Intent(context, InstallResultReceiver::class.java)
                    .setAction(ACTION_INSTALL_RESULT)
                    .setPackage(context.packageName)
                    .putExtra(EXTRA_VERSION, versionName)
                // Mutable: the installer fills in the status extras.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                session.commit(pending.intentSender)
            }
        } catch (e: Throwable) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    internal const val EXTRA_VERSION = "dev.ytlisten.update.VERSION"
}

/** Receives PackageInstaller status: launches the confirmation UI, or reports the outcome to the updater. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateInstaller.ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val updates = Engine.get(context).updates
        Log.i(TAG, "Install status=$status message=$message")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm == null) {
                    updates.onInstallResult(InstallOutcome.Failed("The installer didn't open. Try again."))
                    return
                }
                try {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't open installer", e)
                    updates.onInstallResult(InstallOutcome.Failed("Couldn't open the installer. Open Listen and try again."))
                }
            }
            PackageInstaller.STATUS_SUCCESS -> updates.onInstallResult(InstallOutcome.Success)
            PackageInstaller.STATUS_FAILURE_ABORTED -> updates.onInstallResult(InstallOutcome.Aborted)
            else -> updates.onInstallResult(InstallOutcome.Failed(describe(status, message)))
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
