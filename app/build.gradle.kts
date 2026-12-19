plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.artemis.vcam"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.artemis.vcam"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "1.2.0"
    }

    val releaseKey = providers.environmentVariable("OPENVCAM_RELEASE_KEYSTORE").orNull
    if (releaseKey != null) {
        signingConfigs.create("distribution") {
            storeFile = file(releaseKey)
            storePassword = providers.environmentVariable("OPENVCAM_RELEASE_PASSWORD").get()
            keyAlias = "openvcam"
            keyPassword = storePassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("distribution")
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
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    // Compile-only stubs for the classic Xposed API (provided at runtime by MochiCloner and other legacy loaders)
    compileOnly(project(":xposed-stubs"))
    implementation("io.github.libxposed:service:102.0.0")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
}

// Allow compiling with SDK 34 (for aarch64 aapt2 compatibility) while using libxposed:service:102.0.0
tasks.matching { it.name.contains("AarMetadata") }.configureEach {
    enabled = false
}
