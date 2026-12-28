package dev.ytlisten.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.ytlisten.data.LanLink
import dev.ytlisten.data.availableSyncLinks
import dev.ytlisten.platform.LocalPlatformContext
import dev.ytlisten.platform.applicationContext
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.components.LoadingIndicator
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.SheetAction
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.theme.Slate
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** DemoActivity can display the sheet with a non-pairing sample code, without starting a listener. */
internal val LocalSyncDemo = staticCompositionLocalOf<String?> { null }

/** The platform cancels outstanding work from its lifecycle event, even if no
 * Compose frame can run while hidden. A new foreground session gets a fresh job. */
internal class SyncVisibility(visible: Boolean) {
    private var session by mutableStateOf(if (visible) Job() else null)
    val active get() = session != null
    val sessionKey: Any? get() = session

    fun update(visible: Boolean) {
        if (visible == active) return
        val old = session
        session = if (visible) Job() else null
        old?.cancel()
    }

    suspend fun <T> whileVisible(block: suspend () -> T): T = coroutineScope {
        val activeSession = session ?: throw CancellationException("Listen hidden")
        val work = coroutineContext.job
        val handle = activeSession.invokeOnCompletion { work.cancel() }
        try {
            ensureActive()
            block()
        } finally {
            handle.dispose()
        }
    }
}

private sealed interface Step {
    data object Choose : Step
    data object Scan : Step
    class Scanned(val code: String) : Step
    data object FindNetwork : Step
    data class Network(val links: List<LanLink>) : Step
    class Connect(val scanned: String?, val address: String? = null) : Step
    data class Result(val error: String?) : Step
}

@Composable
internal fun DeviceSyncSheet(onDismiss: () -> Unit) {
    val context = applicationContext(LocalPlatformContext.current)
    val library = LocalDeps.current.library
    val demo = LocalSyncDemo.current
    val foreground = rememberSyncVisibility()
    val active = foreground.active
    var step by remember { mutableStateOf<Step>(Step.Choose) }
    var code by remember { mutableStateOf<String?>(null) }
    fun host(link: LanLink) { step = Step.Connect(null, link.address.hostAddress) }
    if (step == Step.FindNetwork) {
        LaunchedEffect(context) {
            val links = withContext(Dispatchers.IO) { runCatching { availableSyncLinks(context) }.getOrDefault(emptyList()) }
            when (links.size) {
                0 -> step = Step.Result("Connect to a Wi-Fi or Ethernet network with IPv4, then try again.")
                1 -> host(links.single())
                else -> step = Step.Network(links)
            }
        }
    }
    val current = step
    // A permission prompt or native image chooser can return its result before the window
    // becomes active again. Do not open the connection until Listen has the foreground.
    if (current is Step.Scanned && active) {
        LaunchedEffect(current) { step = Step.Connect(current.code) }
    }
    if (current is Step.Connect) {
        LaunchedEffect(current, foreground) {
            val error = try {
                foreground.whileVisible {
                    library.syncDevices(current.scanned, current.address) {
                        if (step === current) code = it
                    }
                }
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                "Sync stopped when you left Listen. Pair again to finish."
            }
            if (step === current) {
                code = null
                step = Step.Result(error)
            }
        }
    }
    val qr = if (demo == "sync-code") "Listen preview only. Open Device sync to create a private one-time code." else code
    SlateSheet(onDismiss) { close ->
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            val (title, message) = when {
                qr != null -> "Scan on your other device" to
                    "Open Settings → Device sync → Scan QR code. Keep this code private. It expires in two minutes."
                current == Step.FindNetwork -> "Checking local networks…" to "Use the network your other device is connected to."
                current is Step.Network -> "Choose a network" to "Select the connection shared with your other device."
                current == Step.Scan -> "Scan QR code" to "Center the code shown in Listen on your other device."
                current is Step.Connect || current is Step.Scanned -> "Syncing devices…" to "Keep both devices on this screen until the sync finishes."
                current is Step.Result && current.error != null -> "Couldn’t sync" to current.error
                current is Step.Result -> "Sync complete" to "Both devices exchanged their libraries and listening stats. New tracks will stream until you download them."
                else -> "Device sync" to "Use the same local network. Show a code on one device and scan it on the other."
            }
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text(title, style = Slate.type.headline, color = Slate.colors.text)
                Spacer(Modifier.height(6.dp))
                Text(message, style = Slate.type.body, color = Slate.colors.textSecondary)
                if (current == Step.Choose && qr == null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Sync listening stats, play history, tracks, favourites, playlists and channels both ways. " +
                            "Removals also sync and can delete downloads. Cleared stats apply to both devices. Audio, settings and sign-ins aren’t sent.",
                        style = Slate.type.small, color = Slate.colors.textSecondary,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            val square = Modifier.align(Alignment.CenterHorizontally).size(260.dp).clip(RoundedCornerShape(18.dp))
            when {
                qr != null -> PairingCode(qr, square)
                current == Step.Choose -> {
                    SheetAction(Icons.Rounded.QrCode2, "Show QR code", { step = Step.FindNetwork })
                    ScanActions(
                        onScan = { if (step == Step.Choose) step = Step.Scan },
                        onCode = { if (step == Step.Choose) step = Step.Scanned(it) },
                        onError = { if (step == Step.Choose) step = Step.Result(it) },
                    )
                }
                current is Step.Network -> current.links.forEach { link ->
                    SheetAction(Icons.Rounded.Lan, link.label, { host(link) }, detail = link.address.hostAddress)
                }
                current is Step.Connect || current is Step.Scanned || current == Step.FindNetwork ->
                    LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                current == Step.Scan && active -> Scanner(square,
                    onCode = { if (step == Step.Scan) step = Step.Connect(it) },
                    onError = { if (step == Step.Scan) step = Step.Result("Can’t open the camera. Close other camera apps or show a code on this device instead.") },
                )
            }
            if (current != Step.Choose || qr != null) {
                Spacer(Modifier.height(12.dp))
                val retry = current is Step.Result && current.error != null
                PillButton(
                    if (retry) "Try again" else if (current is Step.Result) "Done" else "Cancel",
                    {
                        code = null
                        step = Step.Choose
                        if (!retry) close {}
                    },
                    Modifier.align(Alignment.CenterHorizontally),
                    style = PillStyle.Secondary,
                )
            }
        }
    }
}

@Composable
private fun PairingCode(code: String, modifier: Modifier) {
    val bits = remember(code) { QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 1, 1) }
    Canvas(modifier.background(Color.White).semantics { contentDescription = "One-time pairing code" }) {
        val cell = floor(size.minDimension / bits.width)
        // A half-pixel origin causes anti-aliased seams between adjacent black modules.
        val start = Offset(floor((size.width - cell * bits.width) / 2), floor((size.height - cell * bits.height) / 2))
        for (x in 0 until bits.width) for (y in 0 until bits.height) {
            if (bits[x, y]) drawRect(Color.Black, start + Offset(x * cell, y * cell), Size(cell, cell))
        }
    }
}
