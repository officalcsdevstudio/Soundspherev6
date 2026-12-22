plugins {
    id("com.android.application") version "8.5.2"
    id("org.jetbrains.kotlin.android") version "1.9.24"
}

// The GitHub workflow passes these in; the fallbacks keep local builds working.
val appVersion = ((project.findProperty("appVersion") as String?) ?: "").removePrefix("v").ifBlank { "6.1" }
val appCode = ((project.findProperty("appCode") as String?) ?: "").toIntOrNull() ?: 6
val appRepo = (project.findProperty("appRepo") as String?) ?: ""

android {
    namespace = "com.soundsphere.eq"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.soundsphere.eq"
        minSdk = 29
        targetSdk = 34
        versionCode = appCode
        versionName = appVersion
        buildConfigField("String", "REPO", "\"$appRepo\"")
    }
    buildFeatures { buildConfig = true }
    // One fixed signing key, so a new version can be installed over the old one without uninstalling.
    signingConfigs {
        create("app") {
            storeFile = file("soundsphere.p12")
            storePassword = "csdevstudio"
            keyAlias = "soundsphere"
            keyPassword = "csdevstudio"
            storeType = "pkcs12"
        }
    }
    buildTypes {
        getByName("debug") {
            if (file("soundsphere.p12").exists()) signingConfig = signingConfigs.getByName("app")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.srcDirs("src")
            res.srcDirs("res")
        }
    }
}
