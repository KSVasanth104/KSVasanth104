import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.netblock.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.netblock.app"
        minSdk = 26
        targetSdk = 35
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.plus(100)
        versionCode = build ?: 1
        versionName = if (build != null) "1.0 (build $build)" else "1.0 (local)"
    }

    // The cloud build keeps one signing key in GitHub's private build cache (never in the repo),
    // so every new APK installs over the previous one. Local builds use the normal debug key.
    val sideloadKey = rootProject.file("signing/netblock.jks")
    signingConfigs {
        create("netblock") {
            storeFile = sideloadKey
            storePassword = "netblock-sideload"
            keyAlias = "netblock"
            keyPassword = "netblock-sideload"
        }
    }

    buildTypes {
        debug {
            if (sideloadKey.exists()) signingConfig = signingConfigs.getByName("netblock")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (sideloadKey.exists()) "netblock" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
}
