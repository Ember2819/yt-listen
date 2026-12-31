import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.desktop)
    alias(libs.plugins.ksp)
}

val androidBuild = providers.fileContents(rootProject.layout.projectDirectory.file("app/build.gradle.kts")).asText
val listenVersion = Regex("""versionName = "([^"]+)"""").find(androidBuild.get())!!.groupValues[1]

kotlin {
    jvmToolchain(17)

    // Compile the same Kotlin files as the phone. Host APIs live in Android*.kt or
    // in the platform entry points listed here. No source transformation or UI fork.
    sourceSets.main {
        kotlin.srcDir("../app/src/main/java")
        kotlin.exclude(
            "**/Android*.kt",
            "dev/ytlisten/LauncherIcon.kt", "dev/ytlisten/ListenActivity.kt", "dev/ytlisten/YtListenApp.kt",
            "**/core/AppContainer.kt", "**/core/EngineFactory.kt",
            "**/data/Engine.kt", "**/data/Migrations.kt",
            "**/download/DownloadActionReceiver.kt", "**/download/DownloadScheduler.kt",
            "**/download/DownloadWorker.kt",
            "**/extract/YtDlpBackend.kt",
            "**/playback/HapticBass.kt", "**/playback/LivePlayback.kt", "**/playback/MediaControllerPlayer.kt", "**/playback/MediaItems.kt",
            "**/playback/PlaybackBookmarks.kt", "**/playback/PlaybackSearch.kt", "**/playback/PlaybackService.kt",
            "**/playback/QueueOccurrences.kt", "**/playback/ShufflingPlayer.kt", "**/playback/SpectrumTap.kt",
            "**/playback/TrackResolver.kt", "**/playback/TrackSource.kt",
            "**/ui/common/Notifications.kt", "**/ui/preview/Previews.kt", "**/ui/preview/FakeContainer.kt",
            "**/ui/preview/SampleData.kt",
            "**/widget/**",
        )
        kotlin.exclude("**/update/ApkVerifier.kt", "**/update/GitHubUpdateManager.kt", "**/update/InstallSessionStore.kt", "**/update/UpdateCheckWorker.kt", "**/update/UpdateFiles.kt", "**/update/UpdateInstaller.kt")
    }
}

sourceSets.main {
    resources.srcDir("../app/src/main/res")
    resources.include("font/**", "raw/font_license_ofl.txt", "listen/**")
}

// Media samples shared with the phone's tests.
sourceSets.test { resources.srcDir("../app/src/sharedTest/resources") }

// Room needs the shipped schema history to generate auto-migrations. Don't let a
// parallel desktop build write into Android's committed schema directory.
val prepareRoomSchemas by tasks.registering(Sync::class) {
    from("../app/schemas")
    into(layout.buildDirectory.dir("schemas"))
}
ksp { arg("room.schemaLocation", layout.buildDirectory.dir("schemas").get().asFile.path) }
tasks.matching { it.name == "kspKotlin" }.configureEach { dependsOn(prepareRoomSchemas) }

// Each Material icon is a static Kotlin getter. Keep the full API for compilation, then
// package only the extended getters referenced in the actual desktop class files.
// material-icons-core remains intact for components loaded from third-party libraries.
@CacheableTask
abstract class DesktopIcons : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val catalog: RegularFileProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classes: DirectoryProperty
    @get:OutputFile abstract val archive: RegularFileProperty

    @TaskAction fun pack() {
        val path = Regex("androidx/compose/material/icons/(?:[a-z]+/)+[A-Za-z0-9_]+Kt")
        val needed = sortedSetOf<String>()
        classes.asFileTree.matching { include("**/*.class") }.forEach { file ->
            val bytecode = file.readBytes().toString(Charsets.ISO_8859_1)
            path.findAll(bytecode).forEach { needed += it.value + ".class" }
        }
        ZipFile(catalog.get().asFile).use { icons ->
            val entries = needed.mapNotNull { icons.getEntry(it) }
            check(entries.isNotEmpty()) { "Expected extended Material icons in the desktop application." }
            ZipOutputStream(archive.get().asFile.outputStream().buffered()).use { output ->
                entries.forEach { entry ->
                    output.putNextEntry(ZipEntry(entry.name).apply { time = 0 })
                    icons.getInputStream(entry).use { it.copyTo(output) }
                    output.closeEntry()
                }
            }
        }
    }
}

val iconCatalog by configurations.creating { isTransitive = false }
val desktopIcons by tasks.registering(DesktopIcons::class) {
    catalog.set(layout.file(iconCatalog.elements.map { it.single().asFile }))
    classes.set(tasks.named<KotlinCompile>("compileKotlin").flatMap { it.destinationDirectory })
    archive.set(layout.buildDirectory.file("icons/listen-icons.jar"))
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.ui:ui-backhandler:1.9.3")
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.material:material-icons-core:1.7.3")
    iconCatalog("org.jetbrains.compose.material:material-icons-extended-desktop:1.7.3")
    compileOnly(files(iconCatalog))
    runtimeOnly(files(desktopIcons))
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.9.6")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.9.6")
    implementation("org.jetbrains.androidx.navigation:navigation-compose:2.9.1")
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.reorderable)
    implementation(libs.graphics.shapes)
    implementation(libs.newpipe.extractor)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:${libs.versions.coroutines.get()}")
    implementation("androidx.datastore:datastore-preferences-core:${libs.versions.datastore.get()}")
    implementation(libs.room.runtime)
    implementation("androidx.sqlite:sqlite-bundled:2.6.1")
    ksp(libs.room.compiler)
    implementation(libs.zxing)
    implementation("com.github.hypfvieh:dbus-java-core:5.2.2")
    runtimeOnly("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.2")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.coroutines.get()}")
}

tasks.processResources {
    val tokens = mapOf("versionName" to listenVersion)
    inputs.properties(tokens)
    filesMatching("listen/version.properties") { expand(tokens) }
}

// A normal development run uses the host tools. Native builds can bundle the matching
// executables and their notices via scripts/desktop-tools.sh and -PbundleDesktopTools.
val bundledTools = providers.gradleProperty("bundleDesktopTools").isPresent
val nativeResources = layout.buildDirectory.dir("native-resources")

// jpackage's app image copies auxiliary resources as data. Restore executable
// permissions in the image used by both the archive and the native installer.
if (bundledTools && !System.getProperty("os.name").startsWith("Windows")) {
    val mac = System.getProperty("os.name").startsWith("Mac")
    val bin = layout.buildDirectory.dir("compose/binaries/main/app/" +
        if (mac) "Listen.app/Contents/app/resources/bin" else "Listen/lib/app/resources/bin")
    tasks.matching { it.name == "createDistributable" }.configureEach {
        doLast {
            for (name in listOf("ffmpeg", "yt-dlp")) {
                val file = bin.get().file(name).asFile
                check(file.isFile && file.setExecutable(true, false)) { "Missing or non-executable bundled tool: $file" }
            }
        }
    }
}

tasks.test {
    maxHeapSize = "448m"
    if (bundledTools) {
        val host = System.getProperty("os.name").lowercase()
        val os = when {
            host.startsWith("mac") -> "macos"
            host.startsWith("win") -> "windows"
            else -> "linux"
        }
        val arch = if (System.getProperty("os.arch") in listOf("aarch64", "arm64")) "arm64" else "x64"
        val root = nativeResources.get().dir("$os-$arch").asFile
        inputs.dir(root.resolve("bin"))
        systemProperty("compose.application.resources.dir", root)
    }
}

compose.desktop {
    application {
        javaHome = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) }.get()
            .metadata.installationPath.asFile.absolutePath
        mainClass = "dev.ytlisten.MainKt"
        jvmArgs += listOf("-XX:TieredStopAtLevel=1", "-Dfile.encoding=UTF-8", "-Xms24m", "-Xmx512m")
        nativeDistributions {
            if (bundledTools) appResourcesRootDir.set(nativeResources)
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi)
            packageName = "Listen"
            packageVersion = listenVersion.substringBefore('-')
            vendor = "Listen"
            description = "Listen to your library online and offline"
            modules("java.sql", "java.net.http", "jdk.crypto.ec", "jdk.unsupported", "java.naming", "jdk.charsets", "jdk.httpserver", "jdk.net", "jdk.security.auth", "java.management", "java.prefs", "java.desktop")
            linux {
                packageName = "listen"
                menuGroup = "AudioVideo"
                iconFile.set(project.file("src/main/resources/listen/icon.png"))
            }
            macOS {
                bundleID = "dev.ytlisten.desktop"
                iconFile.set(project.file("icons/Listen.icns"))
                infoPlist {
                    extraKeysRawXml = "<key>NSCameraUsageDescription</key><string>Scan a one-time Listen QR code to sync your library on the local network.</string>" +
                        "<key>NSLocalNetworkUsageDescription</key><string>Exchange your library and listening stats with the device you pair.</string>"
                }
            }
            windows {
                menuGroup = "Listen"
                shortcut = true
                iconFile.set(project.file("icons/Listen.ico"))
                upgradeUuid = "bf8ad195-bdfe-4799-9b3c-f642439a4458"
            }
        }
    }
}

// Both Linux packages start from createDistributable, including its executable helper permissions.
if (System.getProperty("os.name") == "Linux") {
    val appCds = providers.gradleProperty("desktopAppCds").isPresent
    val image = layout.buildDirectory.dir("compose/binaries/main/app/Listen")
    val startup = rootProject.file("scripts/desktop-linux-startup.sh")
    val busConfig = rootProject.file("scripts/desktop-test-bus.conf")
    val launcher = project.file("packaging/linux/launcher.c")
    tasks.matching { it.name == "createDistributable" }.configureEach {
        inputs.property("desktopAppCds", appCds)
        if (appCds) {
            inputs.files(startup, busConfig, launcher)
            doLast {
                val process = ProcessBuilder("bash", startup.absolutePath, image.get().asFile.absolutePath)
                    .redirectErrorStream(true).start()
                process.inputStream.bufferedReader().forEachLine { logger.lifecycle(it) }
                check(process.waitFor() == 0) { "Failed to prepare the Linux startup archive" }
            }
        }
    }
    val packageDeb by tasks.registering(Exec::class) {
        group = "compose desktop"
        description = "Package the Linux application image as a Debian installer"
        dependsOn("createDistributable")
        val script = rootProject.file("scripts/desktop-linux-deb.sh")
        val version = listenVersion.substringBefore('-')
        val arch = if (System.getProperty("os.arch") in listOf("arm64", "aarch64")) "arm64" else "amd64"
        inputs.files(script, rootProject.file("LICENSE"))
        inputs.dir(image)
        inputs.property("packageVersion", version)
        outputs.file(layout.buildDirectory.file("compose/binaries/main/deb/listen_${version}-1_$arch.deb"))
        commandLine("bash", script.absolutePath, version)
    }
    tasks.matching { it.name == "packageDistributionForCurrentOS" }.configureEach { dependsOn(packageDeb) }
}
