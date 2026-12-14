import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    // Kotlin 2.0 moved Compose compilation into a compiler plugin; the old
    // `kotlinCompilerExtensionVersion` string is rejected outright.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.detekt)
}

/**
 * Release signing, when a key has been provided.
 *
 * `key.properties` is **not in the repo and must never be**. CI writes it from
 * GitHub Actions secrets immediately before building; a local build can write it
 * by hand. When it is absent — a fork, a contributor without the secrets,
 * anyone cloning to read the source — this is null and every build falls back to
 * the ordinary debug key, so the build never depends on a secret existing.
 *
 * The reason for having a key at all: each CI runner generates its *own* debug
 * keystore, so without this every build was signed differently and
 * `adb install -r` failed with INSTALL_FAILED_UPDATE_INCOMPATIBLE. One key,
 * held only as a secret, makes an installed app upgradeable in place.
 */
val keyProps = Properties().apply {
    val f = rootProject.file("key.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseKey = keyProps.getProperty("storeFile")
    ?.let { rootProject.file(it).exists() } == true

android {
    namespace = "dev.tvsopen"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.tvsopen"
        minSdk = 26
        targetSdk = 34
        versionCode = 50
        versionName = "4.0.3"
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(keyProps.getProperty("storeFile"))
                storePassword = keyProps.getProperty("storePassword")
                keyAlias = keyProps.getProperty("keyAlias")
                keyPassword = keyProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Signed with the project key when one exists, debug-signed otherwise.
        // `assembleDebug` stays the shipped variant and stays debuggable, so
        // `adb shell run-as` can still pull the on-device log without root,
        // which is the entire debugging story for this project.
        debug {
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Findings that predate the lint step are in the baseline; anything new
    // fails the build.
    lint {
        baseline = file("lint-baseline.xml")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        // "Warning-clean by policy" (AGENTS.md), enforced.
        allWarningsAsErrors = true
    }
}

// Static analysis without type resolution, so it needs no compile step.
// Findings that predate detekt are in the baseline; new code must be clean.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    baseline = rootProject.file("config/detekt/baseline.xml")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.kotlinx.coroutines.android)

    // Jetpack Compose. The BOM version and its compileSdk coupling are
    // explained in gradle/libs.versions.toml.
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    // collectAsStateWithLifecycle, used by Session-backed screens.
    implementation(libs.androidx.lifecycle.runtime.compose)
    debugImplementation(libs.compose.ui.tooling)

    // Pure-JVM tests for the protocol layer. No Android, no device: the packet
    // builders and the frame decoder are plain arithmetic on byte arrays, and
    // the double-division bug that made the odometer read 10x low was invisible
    // to the compiler and to every smoke test on a disconnected phone.
    testImplementation(libs.junit)
    // Real org.json for JVM tests (the android.jar stub throws).
    testImplementation(libs.org.json)

    // Embedded OpenStreetMap view for in-app navigation (see
    // dev.tvsopen.nav.maps).
    implementation(libs.osmdroid.android)
}

// CPU budget: see AGENTS.md — local builds pass --no-daemon --max-workers=2
// --no-parallel on the command line; gradle.properties is CI-shaped.
// No extra compiler flags are needed; `-Xjvm-default=all` is the default from
// Kotlin 2.0 and referencing it here broke the script.