package dev.tvsopen.trip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.protocol.SignalKind
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK])
class HudBooleanIconsTest {
    private val expectedU368Mapping: Map<String, HudBooleanIcon> = mapOf(
        "u368.10.voice_assist" to HudBooleanIcon.VOICE_ASSIST,
        "u368.10.location_tag" to HudBooleanIcon.LOCATION_TAG,
        "u368.11.engine_speed_sensor" to HudBooleanIcon.SPEED_SENSOR,
        "u368.11.gear_sensor" to HudBooleanIcon.GEAR_SENSOR,
        "u368.11.side_stand_sensor" to HudBooleanIcon.SIDE_STAND,
        "u368.11.can_error" to HudBooleanIcon.CAN_BUS,
        "u368.11.low_battery" to HudBooleanIcon.BATTERY,
        "u368.11.clutch_switch" to HudBooleanIcon.CLUTCH,
        "u368.11.brake_switch" to HudBooleanIcon.BRAKE,
        "u368.11.electric_start_switch" to HudBooleanIcon.ELECTRIC_START,
        "u368.11.side_stand" to HudBooleanIcon.SIDE_STAND,
        "u368.11.kill_switch" to HudBooleanIcon.KILL_SWITCH,
        "u368.11.es_switch" to HudBooleanIcon.ELECTRIC_START,
        "u368.11.tps_error" to HudBooleanIcon.THROTTLE_VALVE,
        "u368.11.rear_speed_sensor_error" to HudBooleanIcon.SPEED_SENSOR,
        "u368.11.engine_temp_sensor" to HudBooleanIcon.ENGINE_TEMP,
        "u368.11.front_speed_sensor_error" to HudBooleanIcon.SPEED_SENSOR,
        "u368.11.intake_temp_sensor" to HudBooleanIcon.INTAKE_TEMP,
        "u368.11.mil" to HudBooleanIcon.CHECK_ENGINE,
        "u368.11.isg_normal" to HudBooleanIcon.ISG,
        "u368.11.abs_normal" to HudBooleanIcon.ABS,
        "u368.11.neutral" to HudBooleanIcon.NEUTRAL,
        "u368.11.left_turn" to HudBooleanIcon.TURN_LEFT,
        "u368.11.right_turn" to HudBooleanIcon.TURN_RIGHT,
        "u368.11.high_beam" to HudBooleanIcon.HIGH_BEAM,
        "u368.11.ems_mil" to HudBooleanIcon.CHECK_ENGINE,
        "u368.11.abs_mil" to HudBooleanIcon.ABS,
        "u368.11.low_fuel" to HudBooleanIcon.LOW_FUEL,
        "u368.11.side_stand_telltale" to HudBooleanIcon.SIDE_STAND,
        "u368.11.general_warning" to HudBooleanIcon.WARNING,
        "u368.11.engine_started" to HudBooleanIcon.ENGINE_STARTED,
    )

    @Test
    fun `all 31 Ronin U368 boolean signals map to intended telltale icons and semantic colors`() {
        val flags = RoninU368Signals.catalog.signals.filter { it.kind == SignalKind.FLAG }
        assertEquals(31, flags.size)
        assertEquals(expectedU368Mapping.keys, flags.map { it.id }.toSet())

        for (signal in flags) {
            assertEquals(signal.id, expectedU368Mapping.getValue(signal.id), HudBooleanIcons.iconFor(signal.id))
        }
        assertEquals(HudBooleanIcon.entries.toSet(), flags.map { HudBooleanIcons.iconFor(it.id, it.label) }.toSet())

        // Normal-health ABS flag is green when active, while ABS MIL fault telltale is amber.
        assertEquals(HudBooleanIcons.COLOR_ON_GREEN, HudBooleanIcons.defaultOnColorFor("u368.11.abs_normal"))
        assertEquals(HudBooleanIcons.COLOR_ON_AMBER, HudBooleanIcons.defaultOnColorFor("u368.11.abs_mil"))
        assertNotEquals(
            HudBooleanIcons.defaultOnColorFor("u368.11.abs_normal"),
            HudBooleanIcons.defaultOnColorFor("u368.11.abs_mil"),
        )
        assertEquals(HudBooleanIcons.COLOR_ON_GREEN, HudBooleanIcons.defaultOnColorFor("u368.11.isg_normal"))

        // Keyword fallback resolves future vehicle catalog boolean signals cleanly.
        assertEquals(HudBooleanIcon.TURN_LEFT, HudBooleanIcons.iconFor("future.01.ind_l", "Left indicator"))
        assertEquals(HudBooleanIcon.ENGINE_TEMP, HudBooleanIcons.iconFor("future.02.coolant_hi", "Coolant alert"))
        assertEquals(HudBooleanIcon.WARNING, HudBooleanIcons.iconFor("future.99.unknown_bit", "Unmapped bit"))
    }

    @Test
    fun `every HudBooleanIcon matches its standalone 24x24 even-odd SVG asset on disk`() {
        val iconsDir = listOf(
            File("src/main/assets/${HudBooleanIcons.ASSET_DIR}"),
            File("app/src/main/assets/${HudBooleanIcons.ASSET_DIR}"),
        ).first { it.isDirectory }

        val factory = DocumentBuilderFactory.newInstance()
        assertEquals(24, HudBooleanIcon.entries.size)

        for (icon in HudBooleanIcon.entries) {
            val svgFile = File(iconsDir, icon.assetFile)
            assertTrue("Missing SVG asset for $icon: ${svgFile.path}", svgFile.isFile)
            val doc = factory.newDocumentBuilder().parse(svgFile)
            val root = doc.documentElement
            assertEquals("svg", root.tagName)
            assertEquals("0 0 24 24", root.getAttribute("viewBox"))

            val paths = root.getElementsByTagName("path")
            assertEquals("Expected single <path> in ${icon.assetFile}", 1, paths.length)
            val pathElement = paths.item(0) as Element
            assertEquals("evenodd", pathElement.getAttribute("fill-rule"))
            assertEquals("currentColor", pathElement.getAttribute("fill"))
            assertEquals("SVG path mismatch in ${icon.assetFile}", icon.pathData, pathElement.getAttribute("d"))
        }

        val onDiskSvgNames = iconsDir.listFiles().orEmpty().filter { it.extension == "svg" }.map { it.name }.toSet()
        assertEquals(HudBooleanIcon.entries.map { it.assetFile }.toSet(), onDiskSvgNames)
    }

    @Test
    fun `every icon renders tinted pixels within padded bounds and preserves even-odd cutouts`() {
        for (icon in HudBooleanIcon.entries) {
            val tint = icon.defaultOnArgb
            val bmp = renderIconBitmap(icon, tint)
            assertEquals("Expected transparent outer margin for $icon", 0, marginNonTransparentCount(bmp, margin = 4))
            val opaqueCount = exactTintOpaqueCount(bmp, tint)
            assertTrue("Expected opaque tinted body pixels for $icon, got $opaqueCount", opaqueCount > 200)
        }

        // Verify interior EVEN_ODD cutouts punch transparent holes while surrounding bodies stay opaque.
        val neutralBmp = renderIconBitmap(HudBooleanIcon.NEUTRAL, HudBooleanIcons.COLOR_ON_GREEN)
        assertEquals(255, Color.alpha(neutralBmp.getPixel(20, 48)))
        assertEquals(0, Color.alpha(neutralBmp.getPixel(48, 48)))

        val warningBmp = renderIconBitmap(HudBooleanIcon.WARNING, HudBooleanIcons.COLOR_ON_AMBER)
        assertEquals(255, Color.alpha(warningBmp.getPixel(32, 60)))
        assertEquals(0, Color.alpha(warningBmp.getPixel(48, 44)))

        val gearBmp = renderIconBitmap(HudBooleanIcon.GEAR_SENSOR, HudBooleanIcons.COLOR_ON_AMBER)
        assertEquals(255, Color.alpha(gearBmp.getPixel(48, 24)))
        assertEquals(0, Color.alpha(gearBmp.getPixel(48, 48)))

        // Zero-area bounds are a safe no-op.
        val emptyBmp = renderIconBitmap(HudBooleanIcon.BRAKE, HudBooleanIcons.COLOR_ON_RED, RectF(10f, 10f, 10f, 50f))
        assertEquals(0, exactTintOpaqueCount(emptyBmp, HudBooleanIcons.COLOR_ON_RED))
    }

    @Test
    fun `resolveOnColor and resolveOffColor honor automatic defaults and custom palette swatches`() {
        assertEquals(8, HudBooleanIcons.onColorPalette.size)
        assertEquals(8, HudBooleanIcons.onColorPalette.map { it.id }.toSet().size)
        assertEquals(7, HudBooleanIcons.offColorPalette.size)
        assertEquals(7, HudBooleanIcons.offColorPalette.map { it.id }.toSet().size)

        assertEquals(HudBooleanIcons.COLOR_ON_BLUE, HudBooleanIcons.resolveOnColor("u368.11.high_beam"))
        assertEquals(HudBooleanIcons.COLOR_ON_RED, HudBooleanIcons.resolveOnColor("u368.11.low_battery"))
        assertEquals(HudBooleanIcons.DEFAULT_OFF_ARGB, HudBooleanIcons.resolveOffColor("u368.11.high_beam"))

        val violet = HudBooleanIcons.onColorPalette.first { it.id == "violet" }
        val mutedAmber = HudBooleanIcons.offColorPalette.first { it.id == "muted_amber" }
        assertEquals(violet.argb, HudBooleanIcons.resolveOnColor("u368.11.high_beam", customOnArgb = violet.argb))
        assertEquals(
            mutedAmber.argb,
            HudBooleanIcons.resolveOffColor("u368.11.high_beam", customOffArgb = mutedAmber.argb),
        )
    }

    private fun renderIconBitmap(
        icon: HudBooleanIcon,
        tintArgb: Int,
        bounds: RectF = RectF(0f, 0f, 96f, 96f),
    ): Bitmap {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        HudBooleanIcons.drawIcon(Canvas(bmp), icon, bounds, tintArgb, paint, Path())
        return bmp
    }

    private fun marginNonTransparentCount(bmp: Bitmap, margin: Int): Int {
        var count = 0
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                val inMargin = x < margin || x >= bmp.width - margin || y < margin || y >= bmp.height - margin
                if (inMargin && Color.alpha(bmp.getPixel(x, y)) > 0) count++
            }
        }
        return count
    }

    private fun exactTintOpaqueCount(bmp: Bitmap, expectedArgb: Int): Int {
        var count = 0
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                val px = bmp.getPixel(x, y)
                if (Color.alpha(px) == 255) {
                    assertEquals(expectedArgb, px)
                    count++
                }
            }
        }
        return count
    }
}
