import com.android.build.api.variant.FilterConfiguration
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "dev.ytlisten"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.ytlisten"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Release checklist: bump both, then run scripts/release.sh <versionName>. versionCode must always grow;
        // each ABI APK gets versionCode * 10 + ABI index (see androidComponents below).
        versionCode = 22
        versionName = "1.13.0"
        // Read by the in-app updater (no key needed for public repos). Empty = user sets it in Settings.
        buildConfigField("String", "DEFAULT_UPDATE_REPO", "\"Ember2819/yt-listen\"")
    }

    // youtubedl-android bundles Python per ABI (~13 MB each): build one APK per ABI instead of a fat universal one.
    // Install with `./gradlew installDebug` (picks the device's ABI) or app/build/outputs/apk/debug/app-<abi>-debug.apk.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64") // x86_64 for the emulator
            isUniversalApk = false
        }
    }

    // Release signing: keystore.properties at the repo root (gitignored). Falls back to debug signing if absent.
    val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }
    }
    signingConfigs {
        if (keystoreProps != null) create("release") {
            storeFile = file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug {
            // Lets debug and release builds coexist on one device.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        // R8 smoke-test build: release code shrinking + the adb EngineProbeReceiver from src/debug, installed
        // side by side as dev.ytlisten.probe. `./gradlew :app:assembleProbe`; see README "Verifying a release build".
        create("probe") {
            initWith(getByName("release"))
            applicationIdSuffix = ".probe"
            versionNameSuffix = "-probe"
            matchingFallbacks += "release"
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlin { jvmToolchain(17) }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true }
    packaging {
        jniLibs { useLegacyPackaging = true } // required by youtubedl-android (extracts python)
        resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES") }
    }
}

android.sourceSets.getByName("probe") {
    java.srcDir("src/debug/java")
    manifest.srcFile("src/debug/AndroidManifest.xml")
}

// Media samples for the unit tests and the ones that need Android's own media framework.
listOf("test", "androidTest").forEach { android.sourceSets.getByName(it).resources.srcDir("src/sharedTest/resources") }

// Per-ABI version codes so every split APK of a release is an upgrade over the previous release
// (and, on devices that run several ABIs, the 64-bit APK wins): versionCode * 10 + index.
val abiVersionIndex = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86" to 3, "x86_64" to 4)
androidComponents {
    onVariants { variant ->
        val base = android.defaultConfig.versionCode ?: 1
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
            abiVersionIndex[abi]?.let { output.versionCode.set(base * 10 + it) }
        }
    }
}

// Room exports every schema version here (commit them): the baseline for migrations. See data/Migrations.kt.
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(libs.journeyapps.zxing)
    implementation(libs.zxing)
    coreLibraryDesugaring(libs.desugar)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime.ktx)
    implementation(libs.datastore.preferences)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.palette.ktx)
    implementation(libs.reorderable)
    implementation(libs.graphics.shapes)

    implementation(libs.newpipe.extractor)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)

    // No youtubedl ffmpeg artifact (~35 MB/ABI): we only fetch single audio-only formats and never merge/transcode.
    implementation(libs.youtubedl.library)

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
