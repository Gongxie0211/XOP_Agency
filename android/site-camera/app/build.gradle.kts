plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun prop(name: String): String =
    (System.getenv(name) ?: (project.findProperty(name) as String?) ?: "").trim()

android {
    namespace = "jp.crux.sitecamera"
    compileSdk = 36

    defaultConfig {
        applicationId = "jp.crux.sitecamera"
        minSdk = 26
        targetSdk = 36
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        buildConfigField("String", "UPLOAD_URL", "\"" + prop("CRUX_UPLOAD_URL") + "\"")
        buildConfigField("String", "UPLOAD_KEY", "\"" + prop("CRUX_UPLOAD_KEY") + "\"")
    }

    // 署名鍵はリポジトリに置かない。CIのシークレット（環境変数）から読む。
    val ksFile = prop("CRUX_KEYSTORE_PATH")
    val hasKey = ksFile.isNotBlank() && file(ksFile).exists()
    signingConfigs {
        if (hasKey) {
            create("crux") {
                storeFile = file(ksFile)
                storePassword = prop("CRUX_KEYSTORE_PASSWORD")
                keyAlias = prop("CRUX_KEY_ALIAS").ifBlank { "sitecamera" }
                keyPassword = prop("CRUX_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasKey) signingConfigs.getByName("crux") else signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    val camerax = "1.4.1"
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    testImplementation("junit:junit:4.13.2")
}
