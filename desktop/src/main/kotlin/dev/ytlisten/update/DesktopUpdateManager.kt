package dev.ytlisten.update

import dev.ytlisten.BuildConfig
import dev.ytlisten.core.AppUpdate
import dev.ytlisten.core.SettingsRepository
import dev.ytlisten.core.UpdateManager
import dev.ytlisten.core.UpdateState
import dev.ytlisten.extract.Http
import dev.ytlisten.extract.await
import dev.ytlisten.extract.useResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Finds desktop releases on GitHub and opens their page for the listener to install from. It never downloads
 * or runs anything. While [scope] is active and automatic checks are on, it looks once a day in the background.
 */
class DesktopUpdateManager internal constructor(
    private val settings: SettingsRepository,
    scope: CoroutineScope,
    override val currentVersion: String,
    private val platform: DesktopPlatform,
    client: () -> OkHttpClient,
    private val openPage: (String) -> Unit,
) : UpdateManager {
    constructor(settings: SettingsRepository, scope: CoroutineScope) : this(
        settings, scope, BuildConfig.VERSION_NAME, DesktopPlatform.current(),
        { Http.client.newBuilder().callTimeout(20, TimeUnit.SECONDS).build() }, ::openReleasePage,
    )

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = _state.asStateFlow()
    private val work = UpdateWork(scope, _state)
    private val client by lazy(client)

    init {
        scope.launch {
            settings.settings.map { it.autoCheckUpdates }.distinctUntilChanged().collectLatest { enabled ->
                if (!enabled) return@collectLatest
                // Stay out of the way of startup.
                delay(1.minutes)
                while (true) {
                    if (effectiveRepo() != null) check(userInitiated = false)
                    // A quiet check that couldn't reach GitHub leaves the state idle.
                    delay(if (_state.value == UpdateState.Idle) 1.hours else 24.hours)
                }
            }
        }
    }

    override fun parseRepo(input: String): String? = parseGitHubRepo(input)

    private suspend fun effectiveRepo(): String? = effectiveRepo(settings.settings.first().updateRepo)

    private fun effectiveRepo(repo: String?): String? =
        repo?.let(::parseRepo) ?: parseRepo(BuildConfig.DEFAULT_UPDATE_REPO)

    override suspend fun check(userInitiated: Boolean) = work.run { publish ->
        val before = _state.value
        publish(UpdateState.Checking)
        val result = try {
            val prefs = settings.settings.first()
            val repo = effectiveRepo(prefs.updateRepo)
                ?: throw UpdateError("Set a GitHub repository to check for updates.")
            resultFor(repo, fetchNewest(repo, prefs.includePrereleases))
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateError) {
            UpdateState.Failed(e.message)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            UpdateState.Failed(networkMessage(e))
        }
        // A background check shouldn't leave an error on screen the user never asked for, nor hide an update already found.
        publish(if (!userInitiated && result is UpdateState.Failed) before else result)
    }

    private fun resultFor(repo: String, release: GitHubRelease?): UpdateState {
        if (release == null) throw UpdateError("$repo has no releases yet.")
        val remote = release.version ?: throw UpdateError("Couldn't read a version from the tag “${release.tag}”.")
        val local = SemVer.parse(currentVersion)
            ?: throw UpdateError("This build's version ($currentVersion) isn't a valid version.")
        if (remote <= local) return UpdateState.UpToDate(System.currentTimeMillis())
        val version = versionFromTag(release.tag)
        val builds = desktopBuilds(release.assets, platform)
        if (builds.isEmpty()) throw UpdateError("Version $version has no build for ${platform.label}.")
        val page = releasePage(repo, release.tag) ?: throw UpdateError("Couldn't read the release page for version $version.")
        return UpdateState.Available(
            AppUpdate(
                versionName = version,
                title = release.name?.takeIf { it.isNotBlank() } ?: release.tag,
                notes = release.body.trim(),
                publishedAt = release.publishedAt,
                apkUrl = page,
                // The listener picks the package on the page. Only show a size when there is no choice to make.
                apkSizeBytes = builds.singleOrNull()?.size ?: 0,
                htmlUrl = page,
            ),
        )
    }

    private suspend fun fetchNewest(repo: String, includePrereleases: Boolean): GitHubRelease? {
        val base = "https://api.github.com/repos/$repo"
        val latest = if (includePrereleases) null else {
            // /releases/latest skips drafts and pre-releases; a 404 here means "no full release".
            val release = ReleaseJson.release(getJson("$base/releases/latest", repo)) ?: return null
            release.takeIf { it.isEligible(includePrereleases = false) }
        }
        if (latest != null && desktopBuilds(latest.assets, platform).isNotEmpty()) return latest
        // The newest release may only have phone builds.
        val releases = ReleaseJson.releases(getJson("$base/releases?per_page=30", repo))
        return newestDesktopRelease(releases, includePrereleases, platform) ?: latest
    }

    private fun request(url: String) = Request.Builder().url(url)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", USER_AGENT)
        .build()

    private suspend fun getJson(url: String, repo: String): JsonElement? =
        client.newCall(request(url)).useResponse { resp ->
            when {
                resp.isSuccessful -> {
                    val body = runInterruptible(Dispatchers.IO) { resp.body?.string() }.orEmpty()
                    runCatching { Http.json.parseToJsonElement(body) }
                        .getOrElse { throw UpdateError("GitHub sent an unreadable response.") }
                }
                resp.code == 404 -> {
                    // Distinguish "repo missing" from "repo without releases" with one more (cheap) call.
                    if (url.endsWith("/releases/latest") && repoExists(repo)) return@useResponse null
                    throw UpdateError("Couldn't find the public repository $repo on GitHub.")
                }
                resp.code == 403 || resp.code == 429 -> {
                    val retryAfter = resp.header("Retry-After")?.toLongOrNull()
                    if (resp.header("X-RateLimit-Remaining")?.toIntOrNull() == 0 || retryAfter != null || resp.code == 429) {
                        val at = resp.header("X-RateLimit-Reset")?.toLongOrNull()?.let { it * 1000 }
                            ?: retryAfter?.let { System.currentTimeMillis() + it * 1000 }
                        val time = at?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }
                        throw UpdateError("GitHub's rate limit was reached" + (time?.let { ". Try again after $it." } ?: ". Try again later."))
                    }
                    throw UpdateError("GitHub refused the request (HTTP ${resp.code}).")
                }
                resp.code >= 500 -> throw UpdateError("GitHub is having trouble right now (HTTP ${resp.code}). Try again later.")
                else -> throw UpdateError("GitHub returned HTTP ${resp.code}.")
            }
        }

    private suspend fun repoExists(repo: String): Boolean = try {
        client.newCall(request("https://api.github.com/repos/$repo")).await().use { it.isSuccessful }
    } catch (_: IOException) {
        true
    }

    /** Opens the release page and keeps the offer, since installing happens outside the app. */
    override suspend fun downloadAndInstall(update: AppUpdate) = work.run(install = true) { publish ->
        // Only an offer this manager made is ever opened.
        if ((_state.value as? UpdateState.Available)?.update != update) return@run
        try {
            runInterruptible(Dispatchers.IO) { openPage(update.htmlUrl) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            publish(UpdateState.Failed("Couldn't open your browser. Visit ${update.htmlUrl} to install the update."))
        }
    }

    override fun dismiss() = work.dismiss()

    private fun networkMessage(e: Exception): String = when (e) {
        is UnknownHostException -> "You're offline. Connect to the internet and try again."
        is InterruptedIOException -> "GitHub didn't respond in time. Try again."
        is SSLException -> "Couldn't make a secure connection to GitHub."
        is IOException -> "Couldn't reach GitHub. Check your connection."
        else -> "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
    }

    private class UpdateError(override val message: String) : Exception(message)

    private companion object {
        /** Generic, identifies only the app (GitHub's API requires a User-Agent). */
        const val USER_AGENT = "Listen-Desktop-Updater"
    }
}
