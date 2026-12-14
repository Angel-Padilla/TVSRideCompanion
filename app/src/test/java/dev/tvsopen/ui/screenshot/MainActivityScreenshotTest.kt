// The assembled app as it opens: MainActivity, Home tab, bottom navigation,
// disconnected, light theme.
//
// The first-run permission sequence is marked answered beforehand, so onResume
// takes the reconnect branch, finds no Bluetooth grant and no remembered
// scooter, logs, and returns: no permission request, no service start.

package dev.tvsopen.ui.screenshot

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.tvsopen.ui.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK], qualifiers = DEVICE_QUALIFIERS)
class MainActivityScreenshotTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SkipFirstRunPermissions()).around(composeRule)

    @Test
    fun mainActivityLight() {
        composeRule.onRoot().captureRoboImage(roborazziOptions = screenshotOptions)
    }
}
