import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.boumusic.player"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.boumusic.player"
        minSdk = 24
        targetSdk = 37
        versionCode = 31
        versionName = "2.4.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = false
        }

        create("release") {
            val ksPath = System.getenv("RELEASE_KEYSTORE_PATH")
            val ksPass = System.getenv("RELEASE_KEYSTORE_PASSWORD")
            val kAlias = System.getenv("RELEASE_KEY_ALIAS")
            val kPass = System.getenv("RELEASE_KEY_PASSWORD")
            if (!ksPath.isNullOrBlank() && File(ksPath).exists() && !ksPass.isNullOrBlank() && !kAlias.isNullOrBlank() && !kPass.isNullOrBlank()) {
                storeFile = File(ksPath)
                storePassword = ksPass
                keyAlias = kAlias
                keyPassword = kPass
            }
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val releaseSign = signingConfigs.getByName("release")
            signingConfig = if (releaseSign.storeFile != null && releaseSign.storeFile!!.exists()) {
                releaseSign
            } else {
                signingConfigs.getByName("debug")
            }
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
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/DEPENDENCIES"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // AndroidX Core & Lifecycle (compatible Android 7–17 / API 24–37)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.10.1")

    // Jetpack Compose BOM
    val composeBom = platform("androidx.compose:compose-bom:2024.08.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // AndroidX Media3 (ExoPlayer + Session)
    val media3Version = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")

    // Coil for async image loading (album art)
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Apache Commons Net para cliente y streaming FTP
    implementation("commons-net:commons-net:3.10.0")

    // ZXing para generación y codificación de códigos QR
    implementation("com.google.zxing:core:3.5.3")

    // OkHttp para WebDAV y descargas HTTP/HTTPS
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // SMBJ para carpetas compartidas de Windows y Linux (SMB2/SMB3)
    implementation("com.hierynomus:smbj:0.13.0")

    // Testing
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
