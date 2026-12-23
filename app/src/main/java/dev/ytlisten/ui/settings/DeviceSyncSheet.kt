package dev.ytlisten.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.SheetAction
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.theme.Slate
import kotlin.math.floor

/** DemoActivity can display the sheet with a non-pairing sample code, without starting a listener. */
internal val LocalSyncDemo = staticCompositionLocalOf<String?> { null }

private sealed interface Step {
    data object Choose : Step
    data object Scan : Step
    data class Connect(val scanned: String?) : Step
    data class Result(val error: String?) : Step
}

@Composable
internal fun DeviceSyncSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val library = LocalDeps.current.library
    val demo = LocalSyncDemo.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle == Lifecycle.State.RESUMED
    var step by remember { mutableStateOf<Step>(Step.Choose) }
    var code by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        step = if (it) Step.Scan else Step.Result("Allow camera access in Android settings to scan, or show a code on this device instead.")
    }
    val current = step
    if (current is Step.Connect) {
        LaunchedEffect(current, active) {
            if (!active) {
                code = null
                step = Step.Result("Sync stopped when you left Listen. Pair again to finish.")
            } else {
                val error = library.syncDevices(current.scanned) { code = it }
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
                current == Step.Scan -> "Scan QR code" to "Center the code shown in Listen on your other device."
                current is Step.Connect -> "Syncing devices…" to "Keep both devices on this screen until the sync finishes."
                current is Step.Result && current.error != null -> "Couldn’t sync" to current.error
                current is Step.Result -> "Sync complete" to "Both libraries are up to date. New tracks will stream until you download them."
                else -> "Device sync" to "Connect both devices to the same Wi-Fi. Show a code on one and scan it on the other."
            }
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text(title, style = Slate.type.headline, color = Slate.colors.text)
                Spacer(Modifier.height(6.dp))
                Text(message, style = Slate.type.body, color = Slate.colors.textSecondary)
                if (current == Step.Choose && qr == null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Sync listening stats, play history, tracks, favourites, playlists and channels both ways. " +
                            "Removals and cleared stats apply to both devices. Audio, settings and sign-ins stay here.",
                        style = Slate.type.small, color = Slate.colors.textSecondary,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            val square = Modifier.align(Alignment.CenterHorizontally).size(260.dp).clip(RoundedCornerShape(18.dp))
            when {
                qr != null -> PairingCode(qr, square)
                current == Step.Choose -> {
                    SheetAction(Icons.Rounded.QrCode2, "Show QR code", { step = Step.Connect(null) })
                    SheetAction(Icons.Rounded.QrCodeScanner, "Scan QR code", {
                        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            step = Step.Scan
                        } else permission.launch(Manifest.permission.CAMERA)
                    })
                }
                current == Step.Scan && active -> Scanner(square,
                    onCode = { step = Step.Connect(it) },
                    onError = { step = Step.Result("Can’t open the camera. Close other camera apps or show a code on this device instead.") },
                )
            }
            if (current != Step.Choose || qr != null) {
                Spacer(Modifier.height(12.dp))
                val retry = current is Step.Result && current.error != null
                PillButton(
                    if (retry) "Try again" else if (current is Step.Result) "Done" else "Cancel",
                    { if (retry) step = Step.Choose else close {} },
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

@Composable
private fun Scanner(modifier: Modifier, onCode: (String) -> Unit, onError: () -> Unit) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            BarcodeView(context).apply {
                isUseTextureView = true
                decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
                addStateListener(object : CameraPreview.StateListener {
                    override fun cameraError(error: Exception) = onError()
                    override fun previewSized() = Unit
                    override fun previewStarted() = Unit
                    override fun previewStopped() = Unit
                    override fun cameraClosed() = Unit
                })
                decodeSingle { onCode(it.text) }
                resume()
            }
        },
        onRelease = { it.stopDecoding(); it.pause() },
    )
}
