plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Accounts (Firebase) switch on only when app/google-services.json is there.
// It isn't kept in this public repo: the CI build writes it from the
// GOOGLE_SERVICES_JSON secret. Without it Mono builds and runs, and
// Settings › Account says accounts aren't switched on.
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

android {
    namespace = "com.amit.mono"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.amit.mono"
        minSdk = 26
        targetSdk = 34
        versionCode = 8
        versionName = "1.62"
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

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
}
