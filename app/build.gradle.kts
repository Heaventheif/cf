plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.clipforge"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.clipforge"
        minSdk = 36
        targetSdk = 36
        versionCode = 32
        versionName = "3.2"
    }

    buildTypes {
        release {
            // R8 drops unused code (material-icons-extended alone is huge without it).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // The app module is lint-clean; keep it that way (Phase 4.4: CI gate).
        abortOnError = true
    }

    sourceSets.getByName("test").kotlin.srcDirs("$rootDir/Tests/app/test/kotlin")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // The composition root wires :data + :media + :feature + :core-ui.
    implementation(project(":data"))
    implementation(project(":media"))
    implementation(project(":feature"))
    implementation(project(":core-ui"))
    implementation(project(":core-model"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
