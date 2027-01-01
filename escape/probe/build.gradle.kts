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
        // Later targets need a foreground service to record the screen on API 29 to 33.
        targetSdk = 28
        versionCode = 1
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    testImplementation(libs.junit)
}
