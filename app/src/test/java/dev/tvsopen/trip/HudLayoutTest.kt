package dev.tvsopen.trip

import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HudLayoutTest {
    private val root: File = Files.createTempDirectory("hud-test").toFile()
    private val catalog = RoninU368Signals.catalog
    private val speed = requireNotNull(catalog.signal("u368.10.speed"))
    private val rpm = requireNotNull(catalog.signal("u368.10.rpm"))
    private val neutral = requireNotNull(catalog.signal("u368.11.neutral"))
    private val battery = requireNotNull(catalog.signal("u368.18.battery_voltage"))
    private val lapTime = requireNotNull(catalog.signal("u368.16.lap_time"))
    private val lapTrigger = requireNotNull(catalog.signal("u368.16.lap_trigger"))

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun `multiple instances of the same field can coexist and be layered, duplicated, and removed`() {
        var layout = HudLayout()
            .addWidget(speed, isPortrait = false, presentation = Presentation.VALUE, id = "speed-num")
            .addWidget(speed, isPortrait = false, presentation = Presentation.GAUGE, id = "speed-gauge")

        assertEquals(listOf("speed-num", "speed-gauge"), layout.orderedWidgets().map { it.id })
        assertEquals(Presentation.VALUE, layout.widget("speed-num")!!.presentation)
        assertEquals(Presentation.GAUGE, layout.widget("speed-gauge")!!.presentation)

        layout = layout.sendBackward("speed-gauge")
        assertEquals(listOf("speed-gauge", "speed-num"), layout.orderedWidgets().map { it.id })

        layout = layout.bringForward("speed-gauge")
        assertEquals(listOf("speed-num", "speed-gauge"), layout.orderedWidgets().map { it.id })

        layout = layout.duplicateWidget("speed-num", newId = "speed-copy")
        assertEquals(listOf("speed-num", "speed-gauge", "speed-copy"), layout.orderedWidgets().map { it.id })
        assertNotEquals(layout.widget("speed-num")!!.centerX, layout.widget("speed-copy")!!.centerX)

        layout = layout.removeWidget("speed-gauge")
        assertEquals(listOf("speed-num", "speed-copy"), layout.orderedWidgets().map { it.id })
        assertEquals(listOf(0, 1), layout.orderedWidgets().map { it.layerOrder })
    }

    @Test
    fun `widget sanitization keeps elements inside the normalized oriented video rectangle`() {
        val clamped = HudWidget(
            id = "w1",
            signalId = speed.id,
            presentation = Presentation.VALUE,
            centerX = 0.98f,
            centerY = -0.5f,
            width = 0.30f,
            height = 0.20f,
            rotationDegrees = 720f,
            opacity = 1.5f,
            iconOnOpacity = 2.0f,
            iconOffOpacity = -0.3f,
            textOpacity = Float.NaN,
            valueOpacity = -1f,
        ).sanitized()

        assertEquals(0.85f, clamped.centerX, 1e-6f)
        assertEquals(0.10f, clamped.centerY, 1e-6f)
        assertEquals(360f, clamped.rotationDegrees, 1e-6f)
        assertEquals(1f, clamped.opacity, 1e-6f)
        assertEquals(1f, clamped.iconOnOpacity, 1e-6f)
        assertEquals(0f, clamped.iconOffOpacity, 1e-6f)
        assertEquals(1f, clamped.textOpacity, 1e-6f)
        assertEquals(0f, clamped.valueOpacity, 1e-6f)
    }

    @Test
    fun `hud layout and sync offset survive trip store persistence`() {
        val store = TripStore(root)
        val trip = store.create(
            TripManifest(
                id = "trip-hud",
                vehicle = "ronin_u368",
                catalogId = catalog.id,
                catalogRevision = catalog.revision,
                createdWallMs = 1_000L,
                state = CaptureState.READY,
                audioRequested = false,
            ),
        )
        val layout = HudLayout()
            .applyPreset(HudPresets.starter(catalog, isPortrait = true))
            .withSyncDelay(-185L)
        val firstId = layout.orderedWidgets().first().id
        val edited = layout
            .withShowLostFrameWarning(false)
            .updateWidget(firstId) {
            it.copy(
                rotationDegrees = 15f,
                opacity = 0.65f,
                backgroundOpacity = 0.2f,
                iconOnOpacity = 0.9f,
                iconOffOpacity = 0.25f,
                textColorArgb = HudBooleanIcons.COLOR_ON_CYAN,
                textOpacity = 0.55f,
                valueColorArgb = HudBooleanIcons.COLOR_ON_AMBER,
                valueOpacity = 0.8f,
                invertBoolean = true,
                gaugeStyle = GaugeStyle.DIAL,
                barStyle = BarStyle.SEGMENTED,
                onColorArgb = HudBooleanIcons.COLOR_ON_AMBER,
                offColorArgb = HudBooleanIcons.COLOR_OFF_CHARCOAL,
                whenMissing = MissingValueBehavior.HIDE,
            )
        }

        store.saveHud(trip, edited)
        val loaded = requireNotNull(store.loadHud(trip))
        assertEquals(edited, loaded)
        assertEquals(-185L, loaded.hudDelayMs)
        assertFalse(loaded.showLostFrameWarning)
        assertEquals(0.2f, loaded.widget(firstId)!!.backgroundOpacity, 1e-6f)
        assertEquals(0.9f, loaded.widget(firstId)!!.iconOnOpacity, 1e-6f)
        assertEquals(0.25f, loaded.widget(firstId)!!.iconOffOpacity, 1e-6f)
        assertEquals(HudBooleanIcons.COLOR_ON_CYAN, loaded.widget(firstId)!!.textColorArgb)
        assertEquals(0.55f, loaded.widget(firstId)!!.textOpacity, 1e-6f)
        assertEquals(HudBooleanIcons.COLOR_ON_AMBER, loaded.widget(firstId)!!.valueColorArgb)
        assertEquals(0.8f, loaded.widget(firstId)!!.valueOpacity, 1e-6f)
        assertTrue(loaded.widget(firstId)!!.invertBoolean)
        assertEquals(GaugeStyle.DIAL, loaded.widget(firstId)!!.gaugeStyle)
        assertEquals(BarStyle.SEGMENTED, loaded.widget(firstId)!!.barStyle)
        assertEquals(HudBooleanIcons.COLOR_ON_AMBER, loaded.widget(firstId)!!.onColorArgb)
        assertEquals(HudBooleanIcons.COLOR_OFF_CHARCOAL, loaded.widget(firstId)!!.offColorArgb)
        assertEquals(MissingValueBehavior.HIDE, loaded.widget(firstId)!!.whenMissing)
    }

    @Test
    fun `legacy indicator presentation upgrades cleanly to icon`() {
        val layout = HudLayout().addWidget(speed, isPortrait = true, id = "legacy")
        val legacyJson = HudLayoutCodec.encode(layout).replace("\"VALUE\"", "\"INDICATOR\"")
        val upgraded = requireNotNull(HudLayoutCodec.decode(legacyJson))
        assertEquals(Presentation.ICON, upgraded.widget("legacy")!!.presentation)
    }

    @Test
    fun `saved presets produce independent editable copies`() {
        val presets = HudPresetStore(root)
        val starter = HudLayout().applyPreset(HudPresets.starter(catalog, isPortrait = false))
        val saved = presets.save("Track layout", starter.widgets, id = "preset-track")

        val all = presets.listAll(catalog, isPortrait = false)
        assertEquals(listOf("blank", "starter", "preset-track"), all.map { it.id })

        val copyA = HudLayout().applyPreset(saved)
        val copyB = HudLayout().applyPreset(saved)
        assertEquals(saved.widgets.size, copyA.widgets.size)
        assertTrue(copyA.widgets.map { it.id }.intersect(copyB.widgets.map { it.id }.toSet()).isEmpty())

        assertTrue(presets.delete("preset-track"))
        assertFalse(presets.delete("preset-track"))
    }

    @Test
    fun `viewport excludes letterbox bars and hit-tests rotated overlapping widgets front to back`() {
        // 16:9 landscape video inside a 1000x1000 square container -> 1000x562.5 centered vertically
        val vp = VideoViewport.fit(
            containerWidth = 1000f,
            containerHeight = 1000f,
            videoWidth = 1920,
            videoHeight = 1080,
        )
        assertEquals(0f, vp.left, 1e-3f)
        assertEquals(218.75f, vp.top, 1e-3f)
        assertEquals(1000f, vp.width, 1e-3f)
        assertEquals(562.5f, vp.height, 1e-3f)
        assertFalse("letterbox bar excluded", vp.contains(500f, 100f))
        assertTrue(vp.contains(500f, 500f))

        // Wide horizontal bar at center, rotated 90 degrees -> becomes narrow and tall in pixel space
        val back = HudWidget("back", speed.id, Presentation.VALUE, 0.5f, 0.5f, 0.40f, 0.16f, layerOrder = 0)
        val frontRotated = HudWidget(
            id = "front",
            signalId = rpm.id,
            presentation = Presentation.VALUE,
            centerX = 0.5f,
            centerY = 0.5f,
            width = 0.30f, // 300 px before rotation
            height = 0.16f, // 90 px before rotation
            rotationDegrees = 90f,
            layerOrder = 1,
        )
        val widgets = listOf(back, frontRotated)

        // At exact center (500, 500), both overlap -> front wins
        assertEquals("front", vp.hitTest(widgets, 500f, 500f)?.id)
        // 120 px right of center (620, 500): outside rotated front's 90 px horizontal span, inside back's 400 px span
        assertEquals("back", vp.hitTest(widgets, 620f, 500f)?.id)
        // 120 px below center (500, 620): inside rotated front's 300 px vertical span, outside back's 90 px span
        assertEquals("front", vp.hitTest(widgets, 500f, 620f)?.id)
        // Letterbox tap hits nothing
        assertNull(vp.hitTest(widgets, 500f, 50f))
    }

    @Test
    fun `oriented video dimensions swap axes for 90 and 270 degree clips`() {
        val portraitClip = VideoInfo(1920, 1080, rotationDegrees = 90, durationUs = 1_000, hasAudio = false, 0)
        assertEquals(1080, portraitClip.orientedWidth)
        assertEquals(1920, portraitClip.orientedHeight)
        assertTrue(portraitClip.isPortrait)

        val landscapeClip = portraitClip.copy(rotationDegrees = 180)
        assertEquals(1920, landscapeClip.orientedWidth)
        assertEquals(1080, landscapeClip.orientedHeight)
        assertFalse(landscapeClip.isPortrait)
    }

    @Test
    fun `formatter distinguishes missing readings from genuine zero and preserves unknown codes`() {
        val missingSpeed = HudValueFormatter.format(speed, null)
        assertFalse(missingSpeed.hasValue)
        assertEquals("—", missingSpeed.valueText)
        assertNull(missingSpeed.gaugeFraction)

        val zeroSpeed = HudValueFormatter.format(speed, 0L)
        assertTrue(zeroSpeed.hasValue)
        assertEquals("0", zeroSpeed.valueText)
        assertEquals("km/h", zeroSpeed.unitText)
        assertEquals(0f, zeroSpeed.gaugeFraction!!, 1e-6f)

        val volts = HudValueFormatter.format(battery, 125L)
        assertEquals("12.5", volts.valueText)
        assertEquals("V", volts.unitText)

        val flagOn = HudValueFormatter.format(neutral, 1L)
        assertEquals("ON", flagOn.valueText)
        assertEquals(true, flagOn.indicatorActive)

        val invertedOne = HudValueFormatter.format(neutral, 1L, invertBoolean = true)
        assertEquals("OFF", invertedOne.valueText)
        assertEquals(false, invertedOne.indicatorActive)
        val invertedZero = HudValueFormatter.format(neutral, 0L, invertBoolean = true)
        assertEquals("ON", invertedZero.valueText)
        assertEquals(true, invertedZero.indicatorActive)
        val invertedMissing = HudValueFormatter.format(neutral, null, invertBoolean = true)
        assertFalse(invertedMissing.hasValue)
        assertEquals("—", invertedMissing.valueText)
        assertNull(invertedMissing.indicatorActive)

        val killSwitch = requireNotNull(catalog.signal("u368.11.kill_switch"))
        val killAdded = HudLayout().addWidget(killSwitch, isPortrait = false, id = "kill")
        assertTrue(killAdded.widget("kill")!!.invertBoolean)
        val neutralAdded = HudLayout().addWidget(neutral, isPortrait = false, id = "neu")
        assertFalse(neutralAdded.widget("neu")!!.invertBoolean)

        val clock = HudValueFormatter.format(lapTime, (1L shl 16) or (5L shl 8) or 9L)
        assertEquals("01:05:09", clock.valueText)

        val knownTrigger = HudValueFormatter.format(lapTrigger, 1L)
        assertEquals("Lap start", knownTrigger.valueText)
        val unknownTrigger = HudValueFormatter.format(lapTrigger, 7L)
        assertEquals("7", unknownTrigger.valueText)
        assertNotNull(unknownTrigger)
    }
}
