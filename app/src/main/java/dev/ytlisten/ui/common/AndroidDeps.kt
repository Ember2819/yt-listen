package dev.ytlisten.ui.common

import dev.ytlisten.core.AppContainer

fun AppContainer.toUiDeps() =
    UiDeps(
        settings = settings, search = search, library = library, player = player, updates = updates,
        navidrome = navidrome, lyrics = lyrics, chapters = chapters, hasNetwork = ::hasNetwork,
    )
