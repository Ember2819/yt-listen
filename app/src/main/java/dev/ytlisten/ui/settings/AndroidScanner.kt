package dev.ytlisten.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.rounded.Image
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import dev.ytlisten.ui.components.SheetAction

@Composable
internal fun rememberSyncVisibility(): SyncVisibility {
    val owner = LocalLifecycleOwner.current
    val lifecycle = owner.lifecycle
    val foreground = remember(owner) { SyncVisibility(lifecycle.currentState == Lifecycle.State.RESUMED) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ ->
            foreground.update(lifecycle.currentState == Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            foreground.update(false)
        }
    }
    return foreground
}

@Composable
internal fun ScanActions(onScan: () -> Unit, onCode: (String) -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picture = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val code = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = qrSampleSize(bounds.outWidth, bounds.outHeight)
                    }
                    val image = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                        ?: return@runCatching null
                    try {
                        val pixels = IntArray(image.width * image.height)
                        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                        decodeQrPixels(image.width, image.height, pixels)
                    } finally {
                        image.recycle()
                    }
                }.getOrNull()
            }
            if (code != null) onCode(code) else onError(NO_CODE)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) onScan() else onError("Allow camera access in Android settings to scan, or show a code on this device instead.")
    }
    SheetAction(Icons.Rounded.QrCodeScanner, "Scan QR code", {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            onScan()
        } else permission.launch(Manifest.permission.CAMERA)
    })
    SheetAction(Icons.Rounded.Image, "Open QR image", {
        runCatching { picture.launch("image/*") }.onFailure { onError("Couldn’t open the image picker.") }
    })
}

@Composable
internal fun Scanner(modifier: Modifier, onCode: (String) -> Unit, onError: () -> Unit) {
    val context = LocalContext.current
    val camera = remember(context) {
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
        }
    }
    AndroidView(modifier = modifier, factory = { camera })
    LifecycleResumeEffect(camera) {
        camera.decodeSingle { onCode(it.text) }
        camera.resume()
        onPauseOrDispose {
            camera.stopDecoding()
            camera.pause()
        }
    }
}
