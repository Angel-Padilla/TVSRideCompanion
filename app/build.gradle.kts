import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    // Kotlin 2.0 moved Compose compilation into a compiler plugin; the old
    // `kotlinCompilerExtensionVersion` string is rejected outright.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.detekt)
    alias(libs.plugins.roborazzi)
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

    // Robolectric screenshot tests need the merged resources and manifest.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// Reference images are committed, so a visual change shows up in review and a
// verify run fails on any unintended one. See AGENTS.md, "Tests".
roborazzi {
    outputDir.set(file("src/test/screenshots"))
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

// Robolectric's runtime jar, resolved like any other dependency (see
// prepareRobolectricRuntime below). The jar is self-contained.
val robolectricRuntime: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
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
    // viewModel() in a composable: MapNavScreen's engine survives activity recreation.
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    debugImplementation(libs.compose.ui.tooling)

    // Pure-JVM tests for the protocol layer. No Android, no device: the packet
    // builders and the frame decoder are plain arithmetic on byte arrays, and
    // the double-division bug that made the odometer read 10x low was invisible
    // to the compiler and to every smoke test on a disconnected phone.
    testImplementation(libs.junit)
    // Real org.json for JVM tests (the android.jar stub throws).
    testImplementation(libs.org.json)

    // JVM screenshot tests (app/src/test/java/dev/tvsopen/ui/screenshot):
    // Robolectric renders the Compose screens natively, Roborazzi records and
    // compares them against app/src/test/screenshots/. Test-only: none of this
    // reaches debugRuntimeClasspath or the APK. ui-test-manifest is deliberately
    // NOT a debugImplementation — the debug APK is the shipped one, and that
    // artifact would merge an exported androidx ComponentActivity into it. The
    // tests register that activity with Robolectric's package manager instead.
    //
    // Versions are held back on purpose. Roborazzi 1.61+ is compiled with
    // Kotlin 2.3 (metadata 2.3.0), which the Kotlin 2.0.21 compiler cannot
    // read; 1.60.0 is the newest it can. Robolectric 4.18.x fails every test
    // on SDK 34 (NoClassDefFoundError: VirtualDeviceManager$VirtualDeviceListener
    // during activity creation); 4.17 is the newest that works. Raise these
    // together with Kotlin. The Gradle plugin version in settings.gradle.kts
    // must match the Roborazzi libraries.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)

    // Embedded OpenStreetMap view for in-app navigation (see
    // dev.tvsopen.nav.maps).
    implementation(libs.osmdroid.android)

    // Trip recording: rear-camera preview, video capture, review playback, and HUD MP4 export.
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.video)
    implementation(libs.camerax.view)
    implementation(libs.media3.common)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.effect)
    implementation(libs.media3.transformer)

    robolectricRuntime(libs.robolectric.android.all)
}

// Robolectric's Android runtime jar comes through Gradle, not Robolectric.
// Left to itself, Robolectric downloads the ~150 MB jar at test time with its
// own HTTP client, outside Gradle's cache, and CI failed on that download
// (MavenArtifactFetcher IOException, discussion #21). With
// robolectric.dependency.dir set, it reads the jar from that folder and never
// downloads; Gradle fetches it once, with retries, into its cached store.
val robolectricDeps = layout.buildDirectory.dir("robolectric-deps")
val prepareRobolectricRuntime by tasks.registering(Sync::class) {
    from(robolectricRuntime)
    into(robolectricDeps)
}
tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricRuntime)
    val dir = robolectricDeps.get().asFile.absolutePath
    systemProperty("robolectric.dependency.dir", dir)
}

// CPU budget: see AGENTS.md — local builds pass --no-daemon --max-workers=2
// --no-parallel on the command line; gradle.properties is CI-shaped.
// No extra compiler flags are needed; `-Xjvm-default=all` is the default from
// Kotlin 2.0 and referencing it here broke the script.