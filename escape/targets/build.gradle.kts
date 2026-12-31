plugins {
    alias(libs.plugins.android.application)
}

// Test-only apps for escape/run.py. Never shipped with Touch Grass.
android {
    namespace = "org.touchgrass.escape.targets"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        targetSdk = 36
        versionCode = 1
    }

    flavorDimensions += "role"
    productFlavors {
        // The probe recognizes each app by its fill.
        for ((role, fill) in listOf("blocked" to "#FF00FF", "allowed" to "#00FF00", "other" to "#0000FF")) {
            create(role) {
                applicationId = "org.touchgrass.escape.$role"
                resValue("color", "fill", fill)
                resValue("string", "app_name", "Escape $role")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
