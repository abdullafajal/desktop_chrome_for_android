plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val geckoviewVersion: String = providers.gradleProperty("geckoviewVersion").getOrElse("140.+")
val geckoviewNightlyVersion: String = providers.gradleProperty("geckoviewNightlyVersion").getOrElse("140.+")

android {
    namespace = "dev.deskbrowser.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.deskbrowser.app"
        minSdk = 26
        targetSdk = 35
        // CI build number, so every published APK updates the previous one.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "0.1.$build"
    }

    // Two engine channels:
    //  stable  – GeckoView release. Installs Mozilla-signed extensions (addons.mozilla.org).
    //  nightly – GeckoView nightly with signature checks off, so unsigned / Chrome Web Store
    //            (CRX) extensions can be installed too.
    flavorDimensions += "engine"
    productFlavors {
        create("stable") {
            dimension = "engine"
            buildConfigField("boolean", "UNSIGNED_EXTENSIONS", "false")
        }
        create("nightly") {
            dimension = "engine"
            applicationIdSuffix = ".nightly"
            versionNameSuffix = "-nightly"
            buildConfigField("boolean", "UNSIGNED_EXTENSIONS", "true")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so CI artifacts install directly. Replace for Play.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    "stableImplementation"("org.mozilla.geckoview:geckoview:$geckoviewVersion")
    "nightlyImplementation"("org.mozilla.geckoview:geckoview-nightly:$geckoviewNightlyVersion")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (the Android stub throws).
    testImplementation("org.json:json:20240303")
}
