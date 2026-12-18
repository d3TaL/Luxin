plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

val luxinKeystorePath = System.getenv("LUXIN_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val luxinKeystorePassword = System.getenv("LUXIN_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val luxinKeyAlias = System.getenv("LUXIN_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val luxinKeyPassword = System.getenv("LUXIN_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val hasUnifiedSigning = luxinKeystorePath != null &&
    file(luxinKeystorePath).isFile &&
    luxinKeystorePassword != null &&
    luxinKeyAlias != null &&
    luxinKeyPassword != null
val luxinVersionCode = System.getenv("LUXIN_VERSION_CODE")?.toIntOrNull()?.takeIf { it >= 2 } ?: 2

android {
    namespace = "io.github.d3tal.luxin"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.d3tal.luxin"
        minSdk = 34
        targetSdk = 35
        versionCode = luxinVersionCode
        versionName = "0.2.0-tracker"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += "arm64-v8a"
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17 -O3"
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DLUXIN_BUILD_TESTS=OFF"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("../tracker/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (hasUnifiedSigning) {
            create("luxin") {
                storeFile = file(luxinKeystorePath!!)
                storePassword = luxinKeystorePassword
                keyAlias = luxinKeyAlias
                keyPassword = luxinKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (hasUnifiedSigning) {
                signingConfig = signingConfigs.getByName("luxin")
            }
        }
        release {
            if (hasUnifiedSigning) {
                signingConfig = signingConfigs.getByName("luxin")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        prefab = true
    }

    packaging {
        jniLibs {
            pickFirsts += "**/libc++_shared.so"
            pickFirsts += "**/libopencv_java4.so"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.savedstate:savedstate-ktx:1.2.1")
    implementation("androidx.activity:activity-compose:1.9.3")

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("ovh.plrapps:mapcompose:2.12.12")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.opencv:opencv:4.10.0")

    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
