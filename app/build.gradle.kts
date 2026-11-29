import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Release signing is configured via a git-ignored keystore.properties in the project root.
// Without it debug builds still work; release builds are simply unsigned.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) load(FileInputStream(keystorePropsFile))
}

android {
    namespace = "com.takemotions.bridge"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        // Neutral id, unrelated to the display name, so the name can change freely.
        // It can never change once published.
        applicationId = "com.takemotions.bridge"
        // Same floor as Media Bridge / Message Bridge. Features that need more
        // (captions: Android 12, camera: Android 10) are gated at runtime.
        minSdk = 26
        targetSdk = 36
        versionCode = 16
        versionName = "1.0.1"
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Dev builds use the release key too (when it is present), so a phone that has the
            // published APK can take a dev build as an in-place update, and back again.
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    packaging {
        resources {
            // Message: Angus Mail / gimap / activation each ship their own license + notice files.
            pickFirsts += listOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
            // ...and their own provider lists, which must be joined, not overwritten.
            merges += listOf(
                "META-INF/jakarta.providers",
                "META-INF/javamail.providers",
                "META-INF/services/jakarta.mail.Provider",
            )
            excludes += "module-info.class"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.kotlinx.coroutines.android)

    // Tiny localhost HTTP server — one instance per port (8766 media, 8767 captions,
    // 8768 camera, 8769 message).
    implementation(libs.nanohttpd)

    // Captions: Google's on-device speech recognition (alpha), fed external PCM via a pfd.
    // Transcription only — translation is the glasses app's job, so no translate SDK.
    implementation(libs.mlkit.genai.speech)

    // Camera: CameraX. Preview frames come from ImageAnalysis, photos from ImageCapture;
    // both share one ViewPort so what the glasses show is exactly what gets saved.
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    // Message: IMAP via Jakarta Mail (Eclipse Angus) + its Gmail extension (X-GM-RAW search
    // for "category:primary", X-GM-MSGID for a stable message id), and jsoup to turn
    // HTML-only mails into plain text for the glasses.
    implementation(libs.angus.jakarta.mail)
    implementation(libs.angus.gimap)
    implementation(libs.jsoup)

    // MIME / HTML → text checks for Message run on the PC (no phone needed).
    testImplementation(libs.junit)
}
