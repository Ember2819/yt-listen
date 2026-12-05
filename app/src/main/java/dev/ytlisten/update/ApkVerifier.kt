package dev.ytlisten.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest

/**
 * Checks a downloaded APK before it is handed to the installer: same package, newer version code
 * and — most importantly — signed by the same key as the running app. A repo whose releases were
 * hijacked (or simply a different app's releases) can't push its APK through the updater.
 */
object ApkVerifier {
    sealed interface Result {
        data object Ok : Result
        data class Rejected(val message: String) : Result
    }

    fun verify(context: Context, apk: File): Result {
        val pm = context.packageManager
        val archive = archiveInfo(pm, apk) ?: return Result.Rejected("The downloaded file isn't a valid APK.")
        if (archive.packageName != context.packageName) {
            return Result.Rejected(
                if (context.packageName.endsWith(".debug")) {
                    "This is a debug build (${context.packageName}); release APKs (${archive.packageName}) install as a separate app."
                } else {
                    "The APK is for a different app (${archive.packageName}), not ${context.packageName}."
                },
            )
        }
        val installed = installedInfo(pm, context.packageName) ?: return Result.Rejected("Couldn't read this app's own signature.")
        val archiveSigners = signerDigests(archive)
        val installedSigners = signerDigests(installed)
        if (archiveSigners.current.isEmpty()) return Result.Rejected("The APK isn't signed.")
        val sameKey = archiveSigners.current == installedSigners.current ||
            // Key rotation (APK signature scheme v3): the new APK's lineage includes our current key.
            (installedSigners.current.size == 1 && installedSigners.current.single() in archiveSigners.history)
        if (!sameKey) {
            return Result.Rejected(
                "The APK is signed with a different key than this app, so it wasn't installed. " +
                    "Only releases signed by the same developer can update Listen.",
            )
        }
        val archiveCode = PackageInfoCompat.getLongVersionCode(archive)
        val installedCode = PackageInfoCompat.getLongVersionCode(installed)
        if (archiveCode <= installedCode) {
            return Result.Rejected("The APK (version code $archiveCode) isn't newer than the installed app ($installedCode).")
        }
        return Result.Ok
    }

    private class Signers(val current: Set<String>, val history: Set<String>)

    @Suppress("DEPRECATION")
    private fun archiveInfo(pm: PackageManager, apk: File): PackageInfo? =
        runCatching { pm.getPackageArchiveInfo(apk.absolutePath, signatureFlags()) }.getOrNull()

    @Suppress("DEPRECATION")
    private fun installedInfo(pm: PackageManager, pkg: String): PackageInfo? =
        runCatching { pm.getPackageInfo(pkg, signatureFlags()) }.getOrNull()

    @Suppress("DEPRECATION")
    private fun signatureFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Signers {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = info.signingInfo ?: return Signers(emptySet(), emptySet())
            return if (si.hasMultipleSigners()) {
                val all = si.apkContentsSigners.orEmpty().map { sha256(it.toByteArray()) }.toSet()
                Signers(all, all)
            } else {
                val history = si.signingCertificateHistory.orEmpty().map { sha256(it.toByteArray()) }
                // The last entry of the lineage is the current signer.
                Signers(setOfNotNull(history.lastOrNull()), history.toSet())
            }
        }
        val all = info.signatures.orEmpty().map { sha256(it.toByteArray()) }.toSet()
        return Signers(all, all)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
