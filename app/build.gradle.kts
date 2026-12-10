import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ai.delta.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "ai.delta.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // Release signing reads keystore.properties (never committed).
        // In CI it is created from GitHub Secrets: DELTA_KEYSTORE, DELTA_KEYSTORE_PASSWORD,
        // DELTA_KEY_ALIAS, DELTA_KEY_PASSWORD. Locally, generate via scripts/make-keystore.sh.
        if (rootProject.file("keystore.properties").exists()) {
            create("release") {
                val ks = rootProject.file("keystore.properties")
                val props = Properties().apply { ks.inputStream().use { load(it) } }
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
        // Stable debug signing: every CI debug build must share ONE debug
        // key so update-installs work across builds (runners otherwise
        // generate a fresh random debug keystore each time). Created in CI
        // from GitHub Secrets: DELTA_DEBUG_KEYSTORE(+_PASSWORD/_ALIAS/_KEY_PASSWORD).
        if (rootProject.file("debug-keystore.properties").exists()) {
            create("debugStable") {
                val ks = rootProject.file("debug-keystore.properties")
                val props = Properties().apply { ks.inputStream().use { load(it) } }
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            signingConfigs.findByName("debugStable")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":design-system"))
    implementation(project(":linux-runtime"))
    implementation(project(":agent-manager"))
    implementation(project(":provider-manager"))
    implementation(project(":memory-engine"))
    implementation(project(":updater"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}