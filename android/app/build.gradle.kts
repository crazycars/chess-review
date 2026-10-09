plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.mission9lab.chessreview"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mission9lab.chessreview"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        jniLibs {
            // Extract libstockfish.so to nativeLibraryDir at install time so it can be exec'd.
            useLegacyPackaging = true
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.11"
        pip {
            // python-chess 1.11+ ships sdist-only on PyPI; Chaquopy needs a wheel.
            // This wheel is a plain `pip wheel chess==1.11.2` build of that sdist,
            // keeping the app on the same version the desktop skill pins.
            install("libs/chess-1.11.2-py3-none-any.whl")
        }
    }
    sourceSets {
        getByName("main") {
            // Reuse the skill's verified pipeline modules verbatim.
            srcDir(file("../../skills/chess-review-open/scripts"))
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
