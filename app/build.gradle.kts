plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.amit.mono"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.amit.mono"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"
    }
    // A fixed key (kept by the CI build, never in this repo) so new versions install over old ones.
    val ks = System.getenv("MONO_KEYSTORE")
    signingConfigs {
        create("mono") {
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("MONO_KS_PASS")
                keyAlias = "mono"
                keyPassword = System.getenv("MONO_KS_PASS")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (ks != null && file(ks).exists()) signingConfigs.getByName("mono")
                else signingConfigs.getByName("debug")
        }
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
