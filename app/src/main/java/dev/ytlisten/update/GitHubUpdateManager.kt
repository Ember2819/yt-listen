package dev.ytlisten.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import dev.ytlisten.BuildConfig
import dev.ytlisten.core.AppUpdate
import dev.ytlisten.core.SettingsRepository
import dev.ytlisten.core.UpdateManager
import dev.ytlisten.core.UpdateState
import dev.ytlisten.extract.Http
import dev.ytlisten.extract.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * Self-updater backed by the GitHub Releases of a public repo, through the unauthenticated REST API
 * (60 requests/hour/IP, plenty for a daily check). Work runs on the engine scope so leaving the
 * settings screen doesn't cancel a download.
 */
class GitHubUpdateManager(
    context: Context,
    private val settings: SettingsRepository,
    scope: CoroutineScope,
) : UpdateManager {
    private val app = context.applicationContext
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = _state.asStateFlow()
    override val currentVersion: String = BuildConfig.VERSION_NAME

    private val work = UpdateWork(scope, _state)
    private val installSession by lazy { loadInstallSession() }

    // The KTX edit block discards commit()'s result. Don't start an install if persistence failed.
    @SuppressLint("UseKtx")
    private fun loadInstallSession(): ActiveInstallSession<Intent> {
        val prefs = app.getSharedPreferences("update-installer", Context.MODE_PRIVATE)
        return ActiveInstallSession(
            read = { prefs.getInt("session", -1).takeUnless { it == -1 } },
            save = { id ->
                val edit = prefs.edit()
                if (id == null) edit.remove("session") else edit.putInt("session", id)
                edit.commit().also { if (!it) Log.w(TAG, "Couldn't save installer session $id") }
            },
        )
    }

    private val updatesDir get() = File(app.cacheDir, "updates")

    private val client by lazy {
        Http.client.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
    }

    override fun parseRepo(input: String): String? = parseGitHubRepo(input)

    /** The repo in effect: the user's setting, else the build's default. */
    suspend fun effectiveRepo(): String? = effectiveRepo(settings.settings.first().updateRepo)

    private fun effectiveRepo(repo: String?): String? =
        repo?.let(::parseRepo) ?: parseRepo(BuildConfig.DEFAULT_UPDATE_REPO)

    override suspend fun check(userInitiated: Boolean) = work.run { publish ->
        // Don't clobber an update that's already downloading or waiting to install.
        val before = _state.value
        if (before is UpdateState.Downloading || before is UpdateState.ReadyToInstall) return@run
        publish(UpdateState.Checking)
        val result = try {
            val prefs = settings.settings.first()
            val repo = effectiveRepo(prefs.updateRepo)
                ?: throw UpdateError("Set a GitHub repository to check for updates.")
            val release = fetchNewest(repo, prefs.includePrereleases)
            resultFor(repo, release)
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateError) {
            UpdateState.Failed(e.message)
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Update check failed: $e", e)
            UpdateState.Failed(networkMessage(e))
        }
        // A background check shouldn't leave an error on screen the user never asked for, nor hide an update already found.
        publish(if (!userInitiated && result is UpdateState.Failed) before else result)
    }

    private fun resultFor(repo: String, release: GitHubRelease?): UpdateState {
        if (release == null) throw UpdateError("$repo has no releases yet.")
        val remote = release.version ?: throw UpdateError("Couldn't read a version from the tag “${release.tag}”.")
        val local = SemVer.installed(currentVersion, BuildConfig.BUILD_TYPE)
            ?: throw UpdateError("This build's version ($currentVersion) isn't a valid version.")
        if (remote <= local) return UpdateState.UpToDate(System.currentTimeMillis())
        val abis = Build.SUPPORTED_ABIS.toList()
        val asset = pickApk(release.assets, abis)
            ?: throw UpdateError("Version ${versionFromTag(release.tag)} has no APK for this device (${abis.firstOrNull() ?: "unknown ABI"}).")
        return UpdateState.Available(
            AppUpdate(
                versionName = versionFromTag(release.tag),
                title = release.name?.takeIf { it.isNotBlank() } ?: release.tag,
                notes = release.body.trim(),
                publishedAt = release.publishedAt,
                apkUrl = asset.url,
                apkSizeBytes = asset.size,
                htmlUrl = release.htmlUrl,
                apkAssetId = asset.id,
                apkSha256 = asset.sha256,
            ),
        )
    }

    private suspend fun fetchNewest(repo: String, includePrereleases: Boolean): GitHubRelease? {
        val base = "https://api.github.com/repos/$repo"
        val abis = Build.SUPPORTED_ABIS.toList()
        val latest = if (includePrereleases) null else {
            // /releases/latest skips drafts and pre-releases; a 404 here means "no full release".
            val release = ReleaseJson.release(getJson("$base/releases/latest", repo)) ?: return null
            release.takeIf { it.isEligible(includePrereleases = false) }
        }
        if (latest != null && pickApk(latest.assets, abis) != null) return latest

        val releases = ReleaseJson.releases(getJson("$base/releases?per_page=30", repo))
        return newestAndroidRelease(releases, includePrereleases, abis) ?: latest
    }

    private suspend fun getJson(url: String, repo: String): kotlinx.serialization.json.JsonElement? {
        val req = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", USER_AGENT)
            .build()
        val call = client.newCall(req)
        return call.await().use { resp ->
            when {
                resp.isSuccessful -> {
                    val body = call.readBody { resp.body?.string() }.orEmpty()
                    runCatching { Http.json.parseToJsonElement(body) }.getOrElse { throw UpdateError("GitHub sent an unreadable response.") }
                }
                resp.code == 404 -> {
                    if (url.endsWith("/releases/latest")) {
                        // Distinguish "repo missing" from "repo without releases" with one more (cheap) call.
                        if (repoExists(repo)) return null
                    }
                    throw UpdateError("Couldn't find the public repository $repo on GitHub.")
                }
                resp.code == 403 || resp.code == 429 -> {
                    val remaining = resp.header("X-RateLimit-Remaining")?.toIntOrNull()
                    val reset = resp.header("X-RateLimit-Reset")?.toLongOrNull()
                    val retryAfter = resp.header("Retry-After")?.toLongOrNull()
                    if (remaining == 0 || retryAfter != null || resp.code == 429) {
                        val at = reset?.let { it * 1000 } ?: retryAfter?.let { System.currentTimeMillis() + it * 1000 }
                        val time = at?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }
                        throw UpdateError("GitHub's rate limit was reached" + (time?.let { ". Try again after $it." } ?: ". Try again later."))
                    }
                    throw UpdateError("GitHub refused the request (HTTP ${resp.code}).")
                }
                resp.code >= 500 -> throw UpdateError("GitHub is having trouble right now (HTTP ${resp.code}). Try again later.")
                else -> throw UpdateError("GitHub returned HTTP ${resp.code}.")
            }
        }
    }

    private suspend fun repoExists(repo: String): Boolean {
        val req = Request.Builder().url("https://api.github.com/repos/$repo")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", USER_AGENT)
            .build()
        return runCatching { client.newCall(req).await().use { it.isSuccessful } }.getOrDefault(true)
    }

    override suspend fun downloadAndInstall(update: AppUpdate) = work.run(install = true) { publish ->
        val selected = when (val current = _state.value) {
            is UpdateState.Available -> current.update
            is UpdateState.ReadyToInstall -> current.update
            else -> null
        }
        if (update == selected) runDownloadAndInstall(update, null, publish)
    }

    /** Debug-probe hook: runs the verify + install half of the flow on an APK already on disk. */
    internal suspend fun installLocalApk(apk: File, update: AppUpdate) =
        work.run(install = true) { publish -> runDownloadAndInstall(update, apk, publish) }

    private suspend fun runDownloadAndInstall(update: AppUpdate, localApk: File?, publish: (UpdateState) -> Unit) {
        try {
            val owner = currentCoroutineContext()
            val previous = synchronized(work) {
                owner.ensureActive()
                installSession.clear()
            }
            previous?.let { UpdateInstaller.abandon(app, it) }
            val apk = localApk ?: cachedApk(update) ?: download(update, publish)
            when (val verdict = withContext(Dispatchers.IO) { ApkVerifier.verify(app, apk) }) {
                is ApkVerifier.Result.Rejected -> {
                    if (localApk == null) apk.delete()
                    publish(UpdateState.Failed(verdict.message))
                    return
                }
                ApkVerifier.Result.Ok -> Unit
            }
            if (!UpdateInstaller.canInstall(app)) {
                publish(UpdateState.ReadyToInstall(update, needsPermission = true))
                return
            }
            publish(UpdateState.ReadyToInstall(update, needsPermission = false))
            withContext(Dispatchers.IO) {
                UpdateInstaller.install(app, apk) { sessionId, commit ->
                    synchronized(work) {
                        installSession.commit(sessionId, owner, commit)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateError) {
            publish(UpdateState.Failed(e.message))
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Update download/install failed: $e", e)
            publish(UpdateState.Failed(networkMessage(e, downloading = true)))
        }
    }

    private fun apkFile(update: AppUpdate) = File(updatesDir, update.cacheName())

    private suspend fun cachedApk(update: AppUpdate): File? = withContext(Dispatchers.IO) {
        apkFile(update).takeIf { it.matchesAsset(update) }
    }

    /** await() observes cancellation until the headers arrive. A blocked body read needs the same treatment. */
    private suspend fun <T> Call.readBody(block: () -> T): T = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { this@readBody.cancel() }
            if (continuation.isActive) continuation.resumeWith(runCatching(block))
        }
    }

    private suspend fun download(update: AppUpdate, publish: (UpdateState) -> Unit): File = withContext(Dispatchers.IO) {
        updatesDir.mkdirs()
        // Only one update is ever kept on disk.
        updatesDir.listFiles()?.forEach { it.delete() }
        val target = apkFile(update)
        val part = File(updatesDir, target.name + ".part")
        publish(UpdateState.Downloading(update, 0f))
        val req = Request.Builder().url(update.apkUrl).header("User-Agent", USER_AGENT).header("Accept", "application/octet-stream").build()
        val call = Http.downloadClient.newCall(req)
        try {
            call.await().use { resp ->
                if (!resp.isSuccessful) throw UpdateError("The download failed (HTTP ${resp.code}).")
                val body = resp.body ?: throw UpdateError("The download was empty.")
                val total = update.apkSizeBytes.takeIf { it > 0 } ?: body.contentLength()
                val digest = update.apkSha256?.let { MessageDigest.getInstance("SHA-256") }
                var done = 0L
                var lastEmit = 0L
                call.readBody {
                    val input = body.byteStream()
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            if (update.apkSizeBytes > 0 && done + n > update.apkSizeBytes) {
                                throw UpdateError("The download is larger than the published APK. Check for updates again.")
                            }
                            out.write(buf, 0, n)
                            digest?.update(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (total > 0 && now - lastEmit > 120) {
                                lastEmit = now
                                publish(UpdateState.Downloading(update, (done.toFloat() / total).coerceIn(0f, 1f)))
                            }
                        }
                    }
                }
                if (update.apkSizeBytes > 0 && done != update.apkSizeBytes) {
                    throw UpdateError("The download was incomplete ($done of ${update.apkSizeBytes} bytes). Try again.")
                }
                if (digest != null && digest.digest().toHexString() != update.apkSha256) {
                    throw UpdateError("The download doesn't match the published APK. Check for updates again.")
                }
            }
            publish(UpdateState.Downloading(update, 1f))
            if (!part.renameTo(target)) throw IOException("Couldn't save the update")
            target
        } finally {
            part.delete()
        }
    }

    override fun dismiss() {
        val sessionId = synchronized(work) {
            work.dismiss()
            installSession.clear()
        }
        sessionId?.let { UpdateInstaller.abandon(app, it) }
    }

    internal val confirmations get() = installSession.confirmations

    internal fun deferConfirmation(sessionId: Int, request: Intent) {
        synchronized(work) { installSession.defer(sessionId, request) }
    }

    internal fun showConfirmation(confirmation: ActiveInstallSession.Confirmation<Intent>, launch: (Intent) -> Unit) {
        onInstallStatus(confirmation.sessionId, needsConfirmation = true) {
            val request = installSession.take(confirmation) ?: return@onInstallStatus null
            try {
                launch(request)
                null
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't open installer", e)
                InstallOutcome.Failed("Couldn't open the installer. Try again.")
            }
        }
    }

    /** Process the active session's confirmation or terminal outcome alongside dismissal. */
    internal fun onInstallStatus(sessionId: Int, needsConfirmation: Boolean, handle: () -> InstallOutcome?) {
        synchronized(work) {
            val result = installSession.receive(sessionId, handle) ?: return
            // A missing or unlaunchable confirmation leaves the system session waiting for input.
            if (needsConfirmation) UpdateInstaller.abandon(app, sessionId)
            val current = _state.value
            // After recreation, a check may already have published a newer offer.
            if (current != UpdateState.Idle && current !is UpdateState.ReadyToInstall) return
            when (result) {
                InstallOutcome.Success -> {
                    _state.value = UpdateState.UpToDate(System.currentTimeMillis())
                    runCatching { updatesDir.listFiles()?.forEach { it.delete() } }
                }
                InstallOutcome.Aborted -> if (current is UpdateState.ReadyToInstall) {
                    _state.value = UpdateState.Available(current.update)
                }
                is InstallOutcome.Failed -> _state.value = UpdateState.Failed(result.message)
            }
        }
    }

    /** Deletes a downloaded APK once it has been installed (or is otherwise stale). */
    suspend fun cleanUpOldDownloads() {
        val local = SemVer.installed(currentVersion, BuildConfig.BUILD_TYPE) ?: return
        work.cleanUp {
            updatesDir.listFiles()?.forEach { f ->
                val v = cachedVersion(f.name)
                if (v == null || v <= local) f.delete()
            }
        }
    }

    private fun networkMessage(e: Throwable, downloading: Boolean = false): String = when (e) {
        is UnknownHostException -> "You're offline. Connect to the internet and try again."
        is SocketTimeoutException -> "GitHub didn't respond in time. Try again."
        is SSLException -> "Couldn't make a secure connection to GitHub."
        is IOException -> if (downloading) "The download was interrupted. Try again." else "Couldn't reach GitHub. Check your connection."
        else -> "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
    }

    private class UpdateError(override val message: String) : Exception(message)

    companion object {
        private const val TAG = "Updater"
        /** Generic, identifies only the app (GitHub's API requires a User-Agent). */
        const val USER_AGENT = "Listen-Android-Updater"
    }
}

sealed interface InstallOutcome {
    data object Success : InstallOutcome
    data object Aborted : InstallOutcome
    data class Failed(val message: String) : InstallOutcome
}
