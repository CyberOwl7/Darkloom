import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// tools/publish.py sets these. Other builds have no update address, so they never look for updates.
val appVersion = providers.gradleProperty("darkloom.version").getOrElse("0.0.1")
val updateUrl = providers.gradleProperty("darkloom.updateUrl").getOrElse("")

// The release key stays outside the repository. tools/publish.py creates it and passes its place.
val signingFile = providers.environmentVariable("DARKLOOM_SIGNING").orNull

android {
    namespace = "app.darkloom"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "app.darkloom"
        minSdk = 34
        targetSdk = 37
        versionName = appVersion
        // 1.2.3 becomes 10203. Android only installs an update with a higher number.
        versionCode = appVersion.split(".").map(String::toInt).let { (major, minor, patch) -> major * 10_000 + minor * 100 + patch }
        buildConfigField("String", "UPDATE_URL", "\"$updateUrl\"")
    }
    if (signingFile != null) {
        val key = Properties().apply { file(signingFile).reader().use(::load) }
        signingConfigs.create("release") {
            storeFile = file(signingFile).resolveSibling(key.getProperty("storeFile"))
            storePassword = key.getProperty("password")
            keyAlias = key.getProperty("keyAlias")
            keyPassword = key.getProperty("password")
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }
    buildTypes {
        // Release speed with a debug signature, for measuring on a phone. See tools/scroll_test.py.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":design"))
    implementation(project(":engine"))
    implementation(project(":camera"))
    implementation(project(":codes"))
    implementation(project(":gallery"))
    implementation(project(":photo-editor"))
    implementation(project(":video-editor"))
    implementation(project(":search"))
    implementation(project(":cutout"))
    implementation(project(":eraser"))
    implementation(project(":updater"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
}
