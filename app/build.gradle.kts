import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().apply {
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) {
        localFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "net.steampp.wattkit"
    compileSdk = 34

    defaultConfig {
        applicationId = "net.steampp.wattkit"
        minSdk = 24
        targetSdk = 34
        versionCode = 9
        versionName = "1.5.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        // Release signing checks WATTKIT_* env vars first, then optional local.properties
        // entries (wattkit.storeFile / wattkit.storePassword / wattkit.keyAlias / wattkit.keyPassword).
        // In CI or external environments without either, release falls back to debug.
        val storePath = System.getenv("WATTKIT_STORE_FILE")
            ?.takeIf { it.isNotBlank() }
            ?: localProps.getProperty("wattkit.storeFile")?.takeIf { it.isNotBlank() }
        val resolvedStore = storePath?.let { File(it) }
        if (resolvedStore != null && resolvedStore.exists()) {
            create("release") {
                storeFile = resolvedStore
                storePassword = System.getenv("WATTKIT_STORE_PASSWORD")
                    ?: localProps.getProperty("wattkit.storePassword")
                    ?: ""
                keyAlias = System.getenv("WATTKIT_KEY_ALIAS")
                    ?: localProps.getProperty("wattkit.keyAlias")
                    ?: ""
                keyPassword = System.getenv("WATTKIT_KEY_PASSWORD")
                    ?: localProps.getProperty("wattkit.keyPassword")
                    ?: ""
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ".debug"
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
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation("androidx.biometric:biometric:1.1.0")

    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Unit tests for pure-JVM protocol, DNS, TLS, and TOTP logic
    testImplementation("junit:junit:4.13.2")
    // android.jar only stubs org.json; tests for config/subscription parsing need a real implementation.
    testImplementation("org.json:json:20240303")
}
