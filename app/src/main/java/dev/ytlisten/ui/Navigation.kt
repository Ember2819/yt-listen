package dev.ytlisten.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import dev.ytlisten.ui.channel.ChannelScreen
import dev.ytlisten.ui.home.HomeScreen
import dev.ytlisten.ui.library.LibraryScreen
import dev.ytlisten.ui.playlist.PlaylistScreen
import dev.ytlisten.ui.search.SearchScreen
import dev.ytlisten.ui.settings.SettingsScreen
import dev.ytlisten.ui.stats.StatsScreen
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute

@Serializable data object SearchRoute

@Serializable data object LibraryRoute

@Serializable data object SettingsRoute

@Serializable data class ChannelRoute(val id: String)

@Serializable data class PlaylistRoute(val id: Long)

@Serializable data object StatsRoute

private val tabRoutes = listOf<Any>(HomeRoute, SearchRoute, LibraryRoute, SettingsRoute)

/** The floating-nav index a destination is the root of, or null for pushed screens. */
fun tabIndexOf(destination: androidx.navigation.NavDestination): Int? = when {
    destination.hasRoute<HomeRoute>() -> 0
    destination.hasRoute<SearchRoute>() -> 1
    destination.hasRoute<LibraryRoute>() -> 2
    destination.hasRoute<SettingsRoute>() -> 3
    else -> null
}

fun NavHostController.switchTab(index: Int) {
    navigate(tabRoutes[index]) {
        popUpTo(graph.startDestinationId) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Pops anything pushed over a tab's root. False when there was nothing to pop. */
fun NavHostController.popToTab(index: Int): Boolean = popBackStack(tabRoutes[index], inclusive = false)

@Composable
private fun Page(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Slate.colors.bg)) { content() }
}

private val pushed: (androidx.navigation.NavDestination) -> Boolean = { tabIndexOf(it) == null }

@Composable
fun ListenNavHost(controller: NavHostController, modifier: Modifier = Modifier) {
    NavHost(
        controller,
        startDestination = HomeRoute,
        modifier = modifier,
        // Tabs cross-fade; pushed screens slide a short way over what they cover.
        enterTransition = {
            if (pushed(targetState.destination)) fadeIn(tween(220)) + slideInHorizontally(Motion.gentle()) { it / 6 }
            else fadeIn(tween(200, delayMillis = 40))
        },
        exitTransition = { fadeOut(tween(if (pushed(targetState.destination)) 180 else 110)) },
        popEnterTransition = { fadeIn(tween(220)) },
        popExitTransition = {
            if (pushed(initialState.destination)) {
                fadeOut(tween(200)) + slideOutHorizontally(tween(240)) { it / 6 } + scaleOut(tween(240), targetScale = 0.97f)
            } else fadeOut(tween(110))
        },
    ) {
        composable<HomeRoute> { Page { HomeScreen() } }
        composable<SearchRoute> { Page { SearchScreen() } }
        composable<LibraryRoute> { Page { LibraryScreen() } }
        composable<SettingsRoute> { Page { SettingsScreen() } }
        composable<ChannelRoute> { entry -> Page { ChannelScreen(entry.toRoute<ChannelRoute>().id) } }
        composable<PlaylistRoute> { entry -> Page { PlaylistScreen(entry.toRoute<PlaylistRoute>().id) } }
        composable<StatsRoute> { Page { StatsScreen() } }
    }
}
