package dev.ytlisten.ui.theme

import design.dither.theme.DitherPalette
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.core.ThemeMode
import design.dither.theme.ThemeMode as DitherMode

// Settings keep their own enums, so a library update can't change what is stored or what Settings offers.

fun ColorPalette.toDither(): DitherPalette = when (this) {
    ColorPalette.SLATE -> DitherPalette.SLATE
    ColorPalette.GRAPHITE -> DitherPalette.GRAPHITE
    ColorPalette.MOSS -> DitherPalette.MOSS
    ColorPalette.DUNE -> DitherPalette.DUNE
    ColorPalette.PLUM -> DitherPalette.PLUM
    ColorPalette.HARBOR -> DitherPalette.HARBOR
}

fun ThemeMode.toDither(): DitherMode = when (this) {
    ThemeMode.SYSTEM -> DitherMode.SYSTEM
    ThemeMode.LIGHT -> DitherMode.LIGHT
    ThemeMode.DARK -> DitherMode.DARK
    ThemeMode.BLACK -> DitherMode.BLACK
}
