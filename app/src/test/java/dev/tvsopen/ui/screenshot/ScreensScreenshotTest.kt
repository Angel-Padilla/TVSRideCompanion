// Each top-level screen in the disconnected, first-run state, light and dark,
// at the device viewport (what the rider sees without scrolling).

package dev.tvsopen.ui.screenshot

import dev.tvsopen.ui.LogScreen
import dev.tvsopen.ui.OverviewScreen
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK], qualifiers = DEVICE_QUALIFIERS)
class ScreensScreenshotTest : ScreenCaptureBase() {

    @Test fun homeLight() = capture { HomeContent() }

    @Config(qualifiers = NIGHT)
    @Test fun homeDark() = capture { HomeContent() }

    @Test fun overviewLight() = capture { OverviewScreen() }

    @Config(qualifiers = NIGHT)
    @Test fun overviewDark() = capture { OverviewScreen() }

    @Test fun moreLight() = capture { MoreContent() }

    @Config(qualifiers = NIGHT)
    @Test fun moreDark() = capture { MoreContent() }

    @Test fun logLight() = capture { LogScreen() }

    @Config(qualifiers = NIGHT)
    @Test fun logDark() = capture { LogScreen() }

    @Test fun scanLight() = capture { ScanContent() }

    @Config(qualifiers = NIGHT)
    @Test fun scanDark() = capture { ScanContent() }
}
