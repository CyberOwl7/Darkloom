plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.darkloom.engine"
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
    api(project(":core"))
    api(libs.camera.core)
    api(libs.media3.common)
    api(libs.media3.effect)
    api(libs.media3.transformer)
    implementation(libs.exifinterface)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.zxing)
}
