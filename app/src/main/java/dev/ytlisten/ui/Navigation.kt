package dev.ytlisten.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import dev.ytlisten.ui.channel.ChannelScreen
import dev.ytlisten.ui.common.ServerItem
import dev.ytlisten.ui.common.ServerItemKind
import dev.ytlisten.ui.home.HomeScreen
import dev.ytlisten.ui.library.LibraryScreen
import dev.ytlisten.ui.playlist.PlaylistScreen
import dev.ytlisten.ui.search.SearchScreen
import dev.ytlisten.ui.server.ServerItemScreen
import dev.ytlisten.ui.server.ServerScreen
import dev.ytlisten.ui.settings.SettingsScreen
import dev.ytlisten.ui.stats.StatsScreen
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute

@Serializable data object SearchRoute

@Serializable data object LibraryRoute

@Serializable data object SettingsRoute

@Serializable data class ChannelRoute(val id: String)

@Serializable data class PlaylistRoute(val id: Long)

@Serializable data object StatsRoute

@Serializable data object ServerRoute

/** [kind] is a [ServerItemKind]'s name. */
@Serializable data class ServerItemRoute(val kind: String, val id: String)

// Tab IDs stay stable when the optional server destination appears or disappears.
internal const val SERVER_TAB = 4
private val tabRoutes = listOf<Any>(HomeRoute, SearchRoute, LibraryRoute, SettingsRoute, ServerRoute)

/** The floating-nav index a destination is the root of, or null for pushed screens. */
fun tabIndexOf(destination: androidx.navigation.NavDestination): Int? = when {
    destination.hasRoute<HomeRoute>() -> 0
    destination.hasRoute<SearchRoute>() -> 1
    destination.hasRoute<LibraryRoute>() -> 2
    destination.hasRoute<SettingsRoute>() -> 3
    destination.hasRoute<ServerRoute>() -> SERVER_TAB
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

private const val UPDATES_FOCUS_REQUEST = "updatesFocusRequest"

internal fun NavBackStackEntry.requestUpdatesFocus(request: String) {
    savedStateHandle[UPDATES_FOCUS_REQUEST] = request
}

@Composable
private fun Page(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) { content() }
}

private val pushed: (androidx.navigation.NavDestination) -> Boolean = { tabIndexOf(it) == null }

@Composable
fun ListenNavHost(controller: NavHostController, modifier: Modifier = Modifier) {
    NavHost(
        controller,
        startDestination = HomeRoute,
        modifier = modifier,
        // Keep the navigation bar anchored. Only deeper destinations travel horizontally.
        enterTransition = {
            if (pushed(targetState.destination)) {
                fadeIn(tween(180)) + slideInHorizontally(tween(245)) { it / 6 }
            } else fadeIn(tween(165))
        },
        exitTransition = { fadeOut(tween(115)) },
        popEnterTransition = { fadeIn(tween(170)) },
        popExitTransition = {
            if (pushed(initialState.destination)) {
                fadeOut(tween(160)) + slideOutHorizontally(tween(210)) { it / 6 }
            } else fadeOut(tween(115))
        },
    ) {
        composable<HomeRoute> { Page { HomeScreen() } }
        composable<SearchRoute> { Page { SearchScreen() } }
        composable<LibraryRoute> { Page { LibraryScreen() } }
        composable<SettingsRoute> { entry ->
            val handle = entry.savedStateHandle
            val requests = remember(entry) { handle.getStateFlow<String?>(UPDATES_FOCUS_REQUEST, null) }
            val request by requests.collectAsStateWithLifecycle()
            Page {
                SettingsScreen(updatesFocusRequest = request) { handled ->
                    if (handle.get<String>(UPDATES_FOCUS_REQUEST) == handled) {
                        handle.set<String?>(UPDATES_FOCUS_REQUEST, null)
                    }
                }
            }
        }
        composable<ChannelRoute> { entry -> Page { ChannelScreen(entry.toRoute<ChannelRoute>().id) } }
        composable<PlaylistRoute> { entry -> Page { PlaylistScreen(entry.toRoute<PlaylistRoute>().id) } }
        composable<StatsRoute> { Page { StatsScreen() } }
        composable<ServerRoute> { Page { ServerScreen() } }
        composable<ServerItemRoute> { entry ->
            val route = entry.toRoute<ServerItemRoute>()
            Page { ServerItemScreen(ServerItem(ServerItemKind.valueOf(route.kind), route.id)) }
        }
    }
}
