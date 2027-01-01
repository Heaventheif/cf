plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.clipforge.feature"
    compileSdk = 36

    defaultConfig {
        minSdk = 36
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    sourceSets.getByName("test").kotlin.srcDirs("$rootDir/Tests/feature/test/kotlin")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // One-shot still-image cutout tool (BackgroundRemover.kt); the live per-clip background
    // removal runs in :media (CutoutMaskStage) through the same library.
    implementation(libs.mlkit.subject.segmentation)
    implementation(project(":core-model"))
    implementation(project(":core-ui"))
    // The engine PORTS (app.clipforge.media.api) + the preview controller interface; the
    // concrete engines are constructed only in :app's composition root.
    implementation(project(":media"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    // Clip.extras (Map<String, JsonElement>) is public API in :core-model, which holds the
    // serialization runtime as `implementation` (does not propagate) — :feature writes
    // extras directly (ClipExtrasEncoder), so it needs its own compile-classpath copy.
    implementation(libs.kotlinx.serialization.json)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(composeBom)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.compose.ui.test.manifest)
}
