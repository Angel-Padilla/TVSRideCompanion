// Full-length captures of the screens taller than the phone viewport.
//
// Same width and density as the viewport captures, on a canvas tall enough
// that every item is laid out: MoreScreen is a LazyColumn, which composes
// only the items that fit, so a viewport capture never sees its lower cards.
// Home, Log and Scan fit the 800 dp viewport and are not repeated here.

package dev.tvsopen.ui.screenshot

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import dev.tvsopen.ui.OverviewScreen
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 360 dp wide like the device; tall enough for the whole More list, with margin. */
private const val TALL_QUALIFIERS = "w360dp-h4000dp-xxhdpi"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK], qualifiers = TALL_QUALIFIERS)
class TallScreensScreenshotTest : ScreenCaptureBase() {

    @Test fun overviewFullLight() = captureWhole { OverviewScreen() }

    @Config(qualifiers = NIGHT)
    @Test fun overviewFullDark() = captureWhole { OverviewScreen() }

    @Test fun moreFullLight() = captureWhole { MoreContent() }

    @Config(qualifiers = NIGHT)
    @Test fun moreFullDark() = captureWhole { MoreContent() }

    /**
     * Captures, then proves the canvas held everything: a scroll container
     * with room left to scroll means items were cut off (a LazyColumn reports
     * maxValue > value while it can still scroll forward). If a screen grows
     * past the canvas this fails instead of silently dropping its lower cards.
     */
    private fun captureWhole(content: @Composable () -> Unit) {
        capture(content)
        composeRule.onAllNodes(canStillScroll).assertCountEquals(0)
    }

    private val canStillScroll = SemanticsMatcher("can still scroll vertically") { node ->
        val range = node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        range != null && range.maxValue() > range.value()
    }
}
