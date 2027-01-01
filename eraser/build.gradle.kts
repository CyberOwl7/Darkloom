plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.darkloom.eraser"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        minSdk = 34
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.litert)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.test.runner)
}
