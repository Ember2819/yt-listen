package dev.ytlisten.ui.components

import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import java.io.File

/**
 * Keeps downloaded artwork in the private [dataRoot]. Coil's own default is a folder in the shared temporary directory.
 * Call once at startup, before anything draws artwork.
 */
fun installArtworkLoader(dataRoot: File) {
    SingletonImageLoader.setSafe { context ->
        ImageLoader.Builder(context)
            .diskCache { DiskCache.Builder().directory(File(dataRoot, "artwork-cache")).build() }
            .build()
    }
}
