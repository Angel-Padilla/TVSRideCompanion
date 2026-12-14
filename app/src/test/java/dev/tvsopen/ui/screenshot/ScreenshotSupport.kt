// Shared set-up for the JVM screenshot tests.
//
// The screenshots are a visual baseline: recorded once, then verified after
// every UI refactor so a change that "should not change how anything looks"
// is proven not to. Record with `./gradlew :app:recordRoborazziDebug`, verify
// with `./gradlew :app:verifyRoborazziDebug`; references live in
// app/src/test/screenshots/. A plain `testDebugUnitTest` runs these tests but
// captures and compares nothing (Roborazzi's task type is None then).

package dev.tvsopen.ui.screenshot

import android.app.Application
import android.content.ComponentName
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RoborazziOptions
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf

/**
 * One device for every capture: 360x800 dp at xxhdpi is exactly 1080x2400 px,
 * the rider's phone.
 */
const val DEVICE_QUALIFIERS = "w360dp-h800dp-xxhdpi"

/** Robolectric SDK, pinned to targetSdk so rendering does not drift with Robolectric's default. */
const val SCREENSHOT_SDK = 34

/** Appended to the class qualifiers for the dark variant of a capture. */
const val NIGHT = "+night"

/**
 * Up to 1% of pixels may differ before a verify fails. Rendering is native
 * (Skia via Robolectric) on both this machine and the CI runner, but font
 * rasterisation and anti-aliasing can still differ by a few edge pixels
 * between hosts; a real visual change moves far more than 1%.
 */
private const val CHANGE_THRESHOLD = 0.01f

val screenshotOptions = RoborazziOptions(
    compareOptions = RoborazziOptions.CompareOptions(changeThreshold = CHANGE_THRESHOLD),
)

/**
 * Registers `androidx.activity.ComponentActivity` with Robolectric's package
 * manager so `createAndroidComposeRule<ComponentActivity>()` can launch it.
 *
 * Normally `ui-test-manifest` does this as a `debugImplementation`, but the
 * debug APK is the one this project ships, and that artifact would merge an
 * exported test activity into it. Must be the outer rule: it has to run
 * before the compose rule launches the activity.
 */
class RegisterComposeHostActivity : TestRule {
    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                val app = ApplicationProvider.getApplicationContext<Application>()
                shadowOf(app.packageManager).addActivityIfNotPresent(
                    ComponentName(app, ComponentActivity::class.java),
                )
                base.evaluate()
            }
        }
}

/**
 * Marks the first-run permission sequence as already answered, so launching
 * `MainActivity` does not fire the runtime-permission request. Uses the same
 * preference file and key `MainActivity` reads; no production code is touched.
 */
class SkipFirstRunPermissions : TestRule {
    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                ApplicationProvider.getApplicationContext<Application>()
                    .getSharedPreferences("tvsride", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("first_run_complete", true)
                    .commit()
                base.evaluate()
            }
        }
}
