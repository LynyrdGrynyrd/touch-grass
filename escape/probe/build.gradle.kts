plugins {
    alias(libs.plugins.android.application)
}

// Test-only observer for escape/run.py. It instruments itself, so it never restarts another app.
android {
    namespace = "org.touchgrass.escape.probe"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.touchgrass.escape.probe"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
