import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The release signing key lives outside the repository. Point PLATELOG_SIGNING at a properties file with
// storeFile, storePassword, keyAlias and keyPassword to build a signed release.
val signingProps: Properties? = System.getenv("PLATELOG_SIGNING")
    ?.let { file(it) }
    ?.takeIf { it.exists() }
    ?.let { source -> Properties().apply { source.inputStream().use { load(it) } } }

// A server address built into a private build (~/.gradle/gradle.properties: platelogServerUrl=https://host/platelog/).
// Public releases are built with it empty, and each user types their own address at sign-in.
val serverUrl = (findProperty("platelogServerUrl") as String?).orEmpty()
    .let { if (it.isEmpty() || it.endsWith("/")) it else "$it/" }

android {
    namespace = "app.platelog"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.platelog"
        minSdk = 26
        targetSdk = 35
        versionCode = 21
        versionName = "0.21"
        buildConfigField("String", "SERVER_URL", "\"$serverUrl\"")
    }

    signingConfigs {
        if (signingProps != null) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // Screens: Jetpack Compose with Material 3. JSON on the built-in org.json, HTTP on HttpURLConnection.
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1") // update checks, widget refresh
    // Home-screen widget, written like the Compose screens (same version as the expense tracker app).
    implementation("androidx.glance:glance-appwidget:1.1.1")
    // Google's barcode scanner UI (EAN/UPC, GS1 DataMatrix, QR); runs in Play services, so no camera permission is needed.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
