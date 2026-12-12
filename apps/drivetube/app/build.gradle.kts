import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// YouTube changes often, so CI passes the newest NewPipe Extractor release here.
val newpipeExtractorVersion: String =
    (project.findProperty("newpipeExtractorVersion") as String?)
        ?.takeIf { it.isNotBlank() && it != "null" }
        ?: "v0.24.8"
println("Using NewPipe Extractor $newpipeExtractorVersion")

android {
    namespace = "com.drivetube.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.drivetube.app"
        minSdk = 26
        targetSdk = 35
        // Cloud builds number themselves, so the app can tell when a newer one is on the download link.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.plus(100)
        versionCode = build ?: 3
        versionName = if (build != null) "3.1 (build $build)" else "3.1 (local)"
    }

    // One fixed key, so new builds install over old ones and Google Drive sign-in
    // (which is tied to this key's SHA-1) keeps working.
    // The cloud build keeps one signing key in GitHub's private build cache (never in the repo),
    // so every new APK installs over the previous one. Local builds use the normal debug key.
    val sideloadKey = rootProject.file("signing/drivetube.jks")
    signingConfigs {
        create("drivetube") {
            storeFile = sideloadKey
            storePassword = "drivetube-sideload"
            keyAlias = "drivetube"
            keyPassword = "drivetube-sideload"
        }
    }

    buildTypes {
        debug {
            if (sideloadKey.exists()) signingConfig = signingConfigs.getByName("drivetube")
            // Trims the unused parts of the Anthropic library (learning buddy) so the APK stays small.
            // Everything else is kept exactly as written: see proguard-rules.pro.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (sideloadKey.exists()) "drivetube" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/INDEX.LIST",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/versions/*/module-info.class",
                "module-info.class",
                "META-INF/FastDoubleParser-*",
                "META-INF/LICENSE-*",
                "META-INF/NOTICE-*",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.work:work-runtime-ktx:2.10.1")

    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-session:1.6.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.6.1") // live streams (e.g. news channels)
    implementation("androidx.media3:media3-datasource-okhttp:1.6.1") // streaming over the shared connection pool

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("com.google.android.gms:play-services-auth:21.3.0")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:$newpipeExtractorVersion")
    // Learning buddy: Anthropic's official SDK for Claude
    implementation("com.anthropic:anthropic-java:3.21.0")
}
