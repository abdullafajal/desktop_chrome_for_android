plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Real desktop Chromium (Linux, arm64) running on the phone, shown full screen.
android {
    namespace = "dev.deskbrowser.desktop"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.deskbrowser.chrome"
        minSdk = 26
        // 28 on purpose: the browser runs Linux programs from the app's own storage, which
        // Android allows only for apps that target 28 or lower (Termux does the same).
        // Sideloaded, not for the Play Store.
        targetSdk = 28
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "1.0.$build"
        ndk { abiFilters += "arm64-v8a" }
        val rootfs = providers.gradleProperty("rootfsTag").getOrElse("rootfs-v1")
        buildConfigField(
            "String", "ROOTFS_URL",
            "\"https://github.com/abdullafajal/desktop_chrome_for_android/releases/download/$rootfs/rootfs-arm64.tar.gz\"",
        )
        buildConfigField("String", "ROOTFS_VERSION", "\"$rootfs\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // proot and its loader ship as lib*.so so Android extracts them to the native library
    // folder, where they may be executed.
    packaging { jniLibs.useLegacyPackaging = true }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    testImplementation("junit:junit:4.13.2")
}
