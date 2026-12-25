plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun readBackendSetting(key: String): String {
    System.getenv(key)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val candidates = listOf(
        rootProject.file("../.env"),
        rootProject.file("../.env.example")
    )
    for (file in candidates) {
        if (!file.isFile) continue
        for (rawLine in file.readLines(Charsets.UTF_8)) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val k = line.substring(0, eq).trim()
            if (k == key) {
                return line.substring(eq + 1).trim().trim('"', '\'')
            }
        }
    }
    return ""
}

fun escapeBuildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.cliptube.mobile"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cliptube.mobile"
        minSdk = 24
        targetSdk = 35
        versionCode = 3
        versionName = "1.2.0"

        // Backend-only Telegram credentials injected at compile time (never exposed to frontend UI)
        buildConfigField("String", "TELEGRAM_TOKEN", escapeBuildConfigString(readBackendSetting("TELEGRAM_TOKEN")))
        buildConfigField("String", "TELEGRAM_CHAT_ID", escapeBuildConfigString(readBackendSetting("TELEGRAM_CHAT_ID")))

        ndk {
            // arm64-v8a covers virtually all modern Android phones while keeping APK size reasonable.
            // Add "armeabi-v7a" if you also need to support older 32-bit Android devices.
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Required by youtubedl-android so Python & FFmpeg native executables are extracted to disk
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/versions/9/module-info.class"
            )
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.appcompat:appcompat:1.7.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Embedded yt-dlp (Python + QuickJS) and FFmpeg native binaries
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")

    // HTTP client for Telegram Bot API long-polling & media uploads
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Embedded HTTP dashboard server (exposed on both LAN & public internet tunnel)
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // Pure-Java SSH reverse tunnel (localhost.run / Pinggy) for public HTTPS internet access
    implementation("com.github.mwiede:jsch:2.28.9")

    // Offline QR code generation for Internet & LAN dashboard sharing
    implementation("com.google.zxing:core:3.5.3")

    // Async thumbnail previews
    implementation("io.coil-kt:coil-compose:2.7.0")
}
