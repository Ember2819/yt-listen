package dev.ytlisten.update

import android.content.Context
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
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
    private val scope: CoroutineScope,
) : UpdateManager {
    private val app = context.applicationContext
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = _state.asStateFlow()
    override val currentVersion: String = BuildConfig.VERSION_NAME

    private val checkLock = Mutex()
    private var downloadJob: Job? = null
    private val updatesDir get() = File(app.cacheDir, "updates")

    private val client by lazy {
        Http.client.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
    }

    override fun parseRepo(input: String): String? = parseGitHubRepo(input)

    /** The repo in effect: the user's setting, else the build's default. */
    suspend fun effectiveRepo(): String? {
        val s = settings.settings.first()
        return s.updateRepo?.let(::parseRepo) ?: BuildConfig.DEFAULT_UPDATE_REPO.takeIf { it.isNotBlank() }?.let(::parseRepo)
    }

    override suspend fun check(userInitiated: Boolean) {
        // Don't clobber an update that's already downloading or waiting to install.
        when (_state.value) {
            is UpdateState.Downloading, is UpdateState.ReadyToInstall -> return
            else -> Unit
        }
        if (!checkLock.tryLock()) return // a check is already running; its result will land in state
        try {
            scope.launch { runCheck(userInitiated) }.join()
        } finally {
            checkLock.unlock()
        }
    }

    private suspend fun runCheck(userInitiated: Boolean) {
        val prefs = settings.settings.first()
        val repo = effectiveRepo()
        if (repo == null) {
            _state.value = if (userInitiated) UpdateState.Failed("Set a GitHub repository to check for updates.") else UpdateState.Idle
            return
        }
        val before = _state.value
        _state.value = UpdateState.Checking
        _state.value = try {
            val release = fetchNewest(repo, prefs.includePrereleases)
            resultFor(repo, release)
        } catch (e: CancellationException) {
            _state.value = before
            throw e
        } catch (e: UpdateError) {
            UpdateState.Failed(e.message)
        } catch (e: Throwable) {
            Log.w(TAG, "Update check failed: $e", e)
            UpdateState.Failed(networkMessage(e))
        }
        // A background check shouldn't leave an error on screen the user never asked for, nor hide an update already found.
        if (!userInitiated && _state.value is UpdateState.Failed) {
            _state.value = if (before is UpdateState.Failed || before is UpdateState.Available) before else UpdateState.Idle
        }
    }

    private fun resultFor(repo: String, release: GitHubRelease?): UpdateState {
        if (release == null) throw UpdateError("$repo has no releases yet.")
        val remote = release.version ?: throw UpdateError("Couldn't read a version from the tag “${release.tag}”.")
        val local = SemVer.parse(currentVersion) ?: throw UpdateError("This build's version ($currentVersion) isn't a valid version.")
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
            ),
        )
    }

    private suspend fun fetchNewest(repo: String, includePrereleases: Boolean): GitHubRelease? {
        val base = "https://api.github.com/repos/$repo"
        return if (includePrereleases) {
            newestRelease(androidReleases(ReleaseJson.releases(getJson("$base/releases?per_page=30", repo))), includePrereleases = true)
        } else {
            // /releases/latest skips drafts and pre-releases; a 404 here means "no full release".
            val latest = ReleaseJson.release(getJson("$base/releases/latest", repo)) ?: return null
            // The repo may also publish for other platforms: if one of those is the latest, look further back.
            if (latest.hasApk) latest
            else newestRelease(androidReleases(ReleaseJson.releases(getJson("$base/releases?per_page=30", repo))), includePrereleases = false) ?: latest
        }
    }

    private suspend fun getJson(url: String, repo: String): kotlinx.serialization.json.JsonElement? {
        val req = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", USER_AGENT)
            .build()
        return client.newCall(req).await().use { resp ->
            when {
                resp.isSuccessful -> {
                    val body = withContext(Dispatchers.IO) { resp.body?.string() }.orEmpty()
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

    override suspend fun downloadAndInstall(update: AppUpdate) {
        downloadJob?.takeIf { it.isActive }?.let { it.join(); return }
        val job = scope.launch { runDownloadAndInstall(update) }
        downloadJob = job
        job.join()
    }

    /** Debug-probe hook: runs the verify + install half of the flow on an APK already on disk. */
    internal suspend fun installLocalApk(apk: File, update: AppUpdate) = scope.launch { runDownloadAndInstall(update, apk) }.join()

    private suspend fun runDownloadAndInstall(update: AppUpdate, localApk: File? = null) {
        try {
            val apk = localApk ?: cachedApk(update) ?: download(update)
            when (val verdict = withContext(Dispatchers.IO) { ApkVerifier.verify(app, apk) }) {
                is ApkVerifier.Result.Rejected -> {
                    if (localApk == null) apk.delete()
                    _state.value = UpdateState.Failed(verdict.message)
                    return
                }
                ApkVerifier.Result.Ok -> Unit
            }
            if (!UpdateInstaller.canInstall(app)) {
                _state.value = UpdateState.ReadyToInstall(update, needsPermission = true)
                return
            }
            _state.value = UpdateState.ReadyToInstall(update, needsPermission = false)
            withContext(Dispatchers.IO) { UpdateInstaller.install(app, apk, update.versionName) }
        } catch (e: CancellationException) {
            _state.value = UpdateState.Available(update)
            throw e
        } catch (e: UpdateError) {
            _state.value = UpdateState.Failed(e.message)
        } catch (e: Throwable) {
            Log.w(TAG, "Update download/install failed: $e", e)
            _state.value = UpdateState.Failed(networkMessage(e, downloading = true))
        }
    }

    private fun apkFile(update: AppUpdate) = File(updatesDir, "listen-${update.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")}.apk")

    private fun cachedApk(update: AppUpdate): File? =
        apkFile(update).takeIf { it.isFile && (update.apkSizeBytes <= 0 || it.length() == update.apkSizeBytes) }

    private suspend fun download(update: AppUpdate): File = withContext(Dispatchers.IO) {
        updatesDir.mkdirs()
        // Only one update is ever kept on disk.
        updatesDir.listFiles()?.forEach { it.delete() }
        val target = apkFile(update)
        val part = File(updatesDir, target.name + ".part")
        _state.value = UpdateState.Downloading(update, 0f)
        val req = Request.Builder().url(update.apkUrl).header("User-Agent", USER_AGENT).header("Accept", "application/octet-stream").build()
        Http.downloadClient.newCall(req).await().use { resp ->
            if (!resp.isSuccessful) throw UpdateError("The download failed (HTTP ${resp.code}).")
            val body = resp.body ?: throw UpdateError("The download was empty.")
            val total = update.apkSizeBytes.takeIf { it > 0 } ?: body.contentLength()
            var done = 0L
            var lastEmit = 0L
            body.byteStream().use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (total > 0 && now - lastEmit > 120) {
                            lastEmit = now
                            _state.value = UpdateState.Downloading(update, (done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            if (update.apkSizeBytes > 0 && done != update.apkSizeBytes) {
                part.delete()
                throw UpdateError("The download was incomplete ($done of ${update.apkSizeBytes} bytes). Try again.")
            }
        }
        _state.value = UpdateState.Downloading(update, 1f)
        if (!part.renameTo(target)) throw IOException("Couldn't save the update")
        target
    }

    override fun dismiss() {
        downloadJob?.cancel()
        downloadJob = null
        _state.value = UpdateState.Idle
    }

    /** Called by [InstallResultReceiver] with the PackageInstaller outcome. */
    internal fun onInstallResult(result: InstallOutcome) {
        when (result) {
            InstallOutcome.Success -> {
                _state.value = UpdateState.UpToDate(System.currentTimeMillis())
                runCatching { updatesDir.listFiles()?.forEach { it.delete() } }
            }
            InstallOutcome.Aborted -> _state.update { s ->
                if (s is UpdateState.ReadyToInstall) UpdateState.Available(s.update) else s
            }
            is InstallOutcome.Failed -> _state.value = UpdateState.Failed(result.message)
        }
    }

    /** Deletes a downloaded APK once it has been installed (or is otherwise stale). */
    fun cleanUpOldDownloads() {
        val local = SemVer.parse(currentVersion) ?: return
        updatesDir.listFiles()?.forEach { f ->
            val v = SemVer.parse(f.name.removePrefix("listen-").removeSuffix(".part").removeSuffix(".apk"))
            if (v == null || v <= local) f.delete()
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
