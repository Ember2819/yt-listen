package dev.ytlisten.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.core.ThemeMode

val LocalSlateColors = staticCompositionLocalOf { DarkSlate }
private val LocalSlateType = staticCompositionLocalOf { SlateType() }

/** 0 = dithering off, 1 = full. Mirrors [dev.ytlisten.core.Settings.ditherIntensity]. */
val LocalDither = compositionLocalOf { 1f }

/** Extra textures are opt-in, independent of the app's existing illustrations and fades. */
val LocalDitherAccents = compositionLocalOf { 0f }

/** True when the system "remove animations" setting (animator duration scale 0) is on. */
val LocalReduceMotion = staticCompositionLocalOf { false }

object Slate {
    val colors: SlateColors
        @Composable get() = LocalSlateColors.current
    val type: SlateType
        @Composable get() = LocalSlateType.current
}

/** Generous, expressive corners: small things are soft, big surfaces are very round. */
object Radius {
    val xs = 8.dp
    val s = 12.dp
    val m = 16.dp
    val l = 22.dp
    val xl = 28.dp
}

object Motion {
    /** Settles quickly with the faintest overshoot. */
    fun <T> snappy() = spring<T>(dampingRatio = 0.82f, stiffness = 520f)
    fun <T> gentle() = spring<T>(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)
    fun <T> sheet() = spring<T>(dampingRatio = 0.96f, stiffness = 430f)
    fun <T> bouncy() = spring<T>(dampingRatio = 0.72f, stiffness = 680f)

    /** Expressive spatial spring: overshoots visibly, for shapes that morph and things that pop. */
    fun <T> springy() = spring<T>(dampingRatio = 0.78f, stiffness = 540f)

    /** Fast expressive spring for press feedback. */
    fun <T> press() = spring<T>(dampingRatio = 0.86f, stiffness = 1150f)
}

@Composable
fun SlateTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    palette: ColorPalette = ColorPalette.SLATE,
    ditherIntensity: Float = 1f,
    ditherAccents: Boolean = false,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val colors = remember(palette, mode, systemDark) { slateColors(palette, mode, systemDark) }
    val darkTheme = colors.isDark
    val type = remember { SlateType() }
    val reduceMotion = rememberReduceMotion()

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    val intensity = ditherIntensity.coerceIn(0f, 1f)
    CompositionLocalProvider(
        LocalSlateColors provides colors,
        LocalSlateType provides type,
        LocalDither provides intensity,
        LocalDitherAccents provides if (ditherAccents) intensity else 0f,
        LocalReduceMotion provides reduceMotion,
    ) {
        val scheme = remember(colors, palette) { colors.toMaterial(palette) }
        MaterialTheme(
            colorScheme = scheme,
            typography = type.toMaterial(),
            shapes = Shapes(
                extraSmall = RoundedCornerShape(Radius.xs),
                small = RoundedCornerShape(Radius.s),
                medium = RoundedCornerShape(Radius.m),
                large = RoundedCornerShape(Radius.l),
                extraLarge = RoundedCornerShape(Radius.xl),
            ),
        ) {
            // Replaces the Material ripple everywhere.
            CompositionLocalProvider(
                LocalContentColor provides colors.text,
                LocalIndication provides SlateIndication(colors.text),
                content = content,
            )
        }
    }
}

internal fun SlateColors.toMaterial(palette: ColorPalette) =
    (if (isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = accentWash,
        onPrimaryContainer = text,
        secondary = textSecondary,
        onSecondary = bg,
        secondaryContainer = high,
        onSecondaryContainer = text,
        tertiary = accent,
        onTertiary = onAccent,
        background = bg,
        onBackground = text,
        surface = bg,
        onSurface = text,
        surfaceVariant = raised,
        onSurfaceVariant = textSecondary,
        surfaceTint = bg,
        surfaceBright = high,
        surfaceDim = bg,
        surfaceContainerLowest = bg,
        surfaceContainerLow = surface,
        surfaceContainer = raised,
        surfaceContainerHigh = raised,
        surfaceContainerHighest = high,
        inverseSurface = text,
        inverseOnSurface = bg,
        inversePrimary = palette.variant(dark = !isDark).accent,
        outline = hairlineStrong,
        outlineVariant = hairline,
        error = danger,
        onError = bg,
        scrim = Color.Black,
    )

private fun SlateType.toMaterial() = Typography(
    displayLarge = display,
    displayMedium = display,
    displaySmall = display,
    headlineLarge = display,
    headlineMedium = headline,
    headlineSmall = headline,
    titleLarge = headline,
    titleMedium = title,
    titleSmall = bodyStrong,
    bodyLarge = body,
    bodyMedium = body,
    bodySmall = small,
    labelLarge = button,
    labelMedium = small,
    labelSmall = monoSmall,
)

@Composable
private fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    fun read() = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f

    var reduce by remember { mutableStateOf(read()) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduce = read()
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return reduce
}

fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
