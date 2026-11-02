plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.mission9lab.chessreview"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.Johns0n.chessview"
        minSdk = 26
        targetSdk = 35
        versionCode = 7
        versionName = "1.3.0-rc1"
        buildConfigField("boolean", "LLM_COACH_ENABLED", "true")
        ndk {
            abiFilters += "arm64-v8a"
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["allowCleartext"] = "false"
        manifestPlaceholders["appLabel"] = "@string/app_name"

    }

    // Distribution channels. `cn` is the domestic-store pure-tool build: every cloud-LLM
    // surface (settings card, onboarding step, pipeline call) is compiled out via
    // LLM_COACH_ENABLED=false, so the store build has no AI feature to declare.
    flavorDimensions += "distribution"
    productFlavors {
        create("standard") {
            dimension = "distribution"
        }
        create("cn") {
            dimension = "distribution"
            buildConfigField("boolean", "LLM_COACH_ENABLED", "false")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            val storeFilePath = (project.findProperty("RELEASE_STORE_FILE") as String?)
                ?: System.getenv("RELEASE_STORE_FILE")
            if (!storeFilePath.isNullOrBlank()) {
                storeFile = file(storeFilePath)
                storePassword = (project.findProperty("RELEASE_STORE_PASSWORD") as String?)
                    ?: System.getenv("RELEASE_STORE_PASSWORD")
                keyAlias = (project.findProperty("RELEASE_KEY_ALIAS") as String?)
                    ?: System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = (project.findProperty("RELEASE_KEY_PASSWORD") as String?)
                    ?: System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val releaseSigning = signingConfigs.getByName("release")
            signingConfig = releaseSigning

        }
    }
    buildTypes {
        debug { manifestPlaceholders["allowCleartext"] = "true" }
        create("qa") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".qa"
            manifestPlaceholders["appLabel"] = "国际象棋复盘 · 自动化测试"
            matchingFallbacks += "debug"
        }
        create("preview") {
            initWith(getByName("release"))
            isShrinkResources = true
            applicationIdSuffix = ".rc"
            versionNameSuffix = "-preview"
            manifestPlaceholders["appLabel"] = "国际象棋复盘 · 候选测试"
            matchingFallbacks += "release"
        }
    }
    testBuildType = "qa"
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
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("junit:junit:4.13.2")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.security:security-crypto:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

}

// A public release must never silently inherit the debug certificate.
gradle.taskGraph.whenReady {
    if (allTasks.any { it.name == "packageRelease" || it.name == "packagePreview" || it.name == "signReleaseBundle" }) {
        val signing = android.signingConfigs.getByName("release")
        check(signing.storeFile?.isFile == true && !signing.storePassword.isNullOrBlank() && !signing.keyAlias.isNullOrBlank() && !signing.keyPassword.isNullOrBlank()) {
            "Release signing missing. Use android/release.ps1 with the local signing file; debug signing fallback is forbidden."
        }
    }
}
