plugins {
    id("com.android.application")
}

android {
    namespace = "com.mombotro.taskwatch"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mombotro.taskwatch"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
