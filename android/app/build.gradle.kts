plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Path to the unzipped "OpenCV-android-sdk" folder (https://opencv.org/releases/, Android).
val opencvSdk: String = (findProperty("opencvSdk") as String?)
    ?: System.getenv("OPENCV_ANDROID_SDK")
    ?: throw GradleException("Set -PopencvSdk=<path to OpenCV-android-sdk> or env OPENCV_ANDROID_SDK")

android {
    namespace = "com.smartscan.print"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.smartscan.print"
        minSdk = 28
        targetSdk = 34
        versionCode = 5
        versionName = "1.4.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared", "-DOPENCV_ANDROID_SDK=$opencvSdk")
                cppFlags += "-std=c++17"
            }
        }
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("KEYSTORE_PATH")
            if (!ks.isNullOrBlank()) {
                storeFile = file(ks)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (!System.getenv("KEYSTORE_PATH").isNullOrBlank())
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // libopencv_java4.so comes from the OpenCV Android SDK.
    sourceSets["main"].jniLibs.srcDir("$opencvSdk/sdk/native/libs")
    packaging {
        jniLibs.pickFirsts += listOf("**/libopencv_java4.so", "**/libc++_shared.so")
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") // Apache-2.0, runs on the phone (PDF passwords)
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0-beta1")
    testImplementation("junit:junit:4.13.2")
    // Offline OCR (Tesseract). Language data lives in assets/tessdata (downloaded by the build workflow).
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
}
