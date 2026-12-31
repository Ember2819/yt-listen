package dev.ytlisten

import java.util.Properties

object BuildConfig {
    const val DEFAULT_UPDATE_REPO = "Ember2819/yt-listen"
    val VERSION_NAME: String = Properties().apply {
        checkNotNull(BuildConfig::class.java.getResourceAsStream("/listen/version.properties")).use(::load)
    }.getProperty("version")
}
