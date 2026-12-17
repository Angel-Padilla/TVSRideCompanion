package dev.tvsopen.trip

import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import dev.tvsopen.protocol.Checksum
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK])
class TripExportTest {
    private val root: File = Files.createTempDirectory("trip-export-test").toFile()
    private val store = TripStore(root)
    private val catalog = RoninU368Signals.catalog

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun createFixtureTrip(): Pair<TripFiles, TripManifest> {
        val manifest = TripManifest(
            id = "trip-exp",
            vehicle = "ronin_u368",
            catalogId = catalog.id,
            catalogRevision = catalog.revision,
            createdWallMs = 10_000L,
            state = CaptureState.READY,
            audioRequested = true,
            anchors = SyncAnchors(videoZeroMonoNs = 1_000_000_000L),
            video = VideoInfo(1280, 720, rotationDegrees = 0, durationUs = 4_000_000L, hasAudio = true, 0L),
        )
        val files = store.create(manifest)
        files.video.writeBytes(ByteArray(40_960) { (it * 31 + 7).toByte() })
        return files to manifest
    }

    private fun sha256(file: File): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes())

    private fun speedFrame(kmh: Int): ByteArray = U368Fixture.speed.copyOf().also {
        it[2] = kmh.toByte()
        Checksum.apply(it)
    }

    private fun gearFrame(gear: Int): ByteArray = U368Fixture.status.copyOf().also {
        it[5] = (gear and 0x0F).toByte()
        Checksum.apply(it)
    }

    private fun engineFrame(decivolts: Int): ByteArray = U368Fixture.engine.copyOf().also {
        it[11] = decivolts.toByte()
        Checksum.apply(it)
    }

    @Test
    fun `export job snapshots layout revision and sync offset and recovers after interruption`() {
        val (files, manifest) = createFixtureTrip()
        val layoutV1 = HudLayout()
            .applyPreset(HudPresets.starter(catalog, isPortrait = false))
            .withSyncDelay(120L)
        val snapshot = ExportJobSnapshot(
            jobId = "exp-1",
            tripId = manifest.id,
            mode = ExportMode.WITH_HUD,
            layout = layoutV1,
            status = ExportStatus.RUNNING,
            progressPercent = 45,
            startedWallMs = 99L,
        )
        val strayTemp = File(files.dir, "export-exp-1.tmp.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        ExportJobStore.save(files, snapshot)

        // Editor changes after export starts do not mutate the saved export snapshot.
        val layoutV2 = layoutV1.withSyncDelay(-300L).removeWidget(layoutV1.widgets.first().id)
        store.saveHud(files, layoutV2)
        assertNotEquals(layoutV2.revision, ExportJobStore.load(files)!!.layoutRevision)
        assertEquals(120L, ExportJobStore.load(files)!!.hudDelayMs)

        // Process interruption recovery marks RUNNING job FAILED and deletes partial temp file.
        val recovered = requireNotNull(ExportJobStore.recoverIfInterrupted(files))
        assertEquals(ExportStatus.FAILED, recovered.status)
        assertEquals(layoutV1, recovered.layout)
        assertFalse(strayTemp.exists())
    }

    @Test
    fun `export space check reserves source video size plus working headroom`() {
        val (files, _) = createFixtureTrip()
        val required = files.video.length() + ExportJobStore.EXPORT_HEADROOM_BYTES
        assertTrue(ExportJobStore.hasExportSpace(files, required))
        assertFalse(ExportJobStore.hasExportSpace(files, required - 1L))
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `hud bitmap overlay updates speed gear and voltage at media times and caches unchanged frames`() {
        val (files, manifest) = createFixtureTrip()
        val originalHash = sha256(files.video)

        // Journal starts at 1_000_000_000 ns (= videoZeroMonoNs).
        val header = JournalHeader("ronin_u368", catalog.id, catalog.revision, monoStartNs = 1_000_000_000L, 0L)
        val journal = Journal(
            header = header,
            records = listOf(
                LinkRecord(0, true),
                FrameRecord(0, speedFrame(0)),
                FrameRecord(0, gearFrame(1)),
                FrameRecord(0, engineFrame(125)),
                FrameRecord(1_000_000, speedFrame(48)),
                FrameRecord(1_000_000, gearFrame(3)),
                FrameRecord(2_000_000, engineFrame(141)),
                EndRecord(4_000_000),
            ),
            complete = true,
            skippedLines = 0,
        )
        val timeline = TripTimeline.build(journal, catalog)

        val starter = HudLayout()
            .applyPreset(HudPresets.starter(catalog, isPortrait = false))
            .addWidget(requireNotNull(catalog.signal("u368.18.battery_voltage")), isPortrait = false, id = "volts")

        val reqA = TripExportRequest(files, manifest, catalog, journal, timeline, starter)
        val overlayA = HudBitmapOverlay(reqA)
        overlayA.configure(Size(640, 360))

        val bmp0 = overlayA.getBitmap(0L)
        val gen0 = bmp0.generationId
        // Frame at 33 ms: no telemetry changed -> same bitmap and generationId (no GL texture re-upload).
        val bmp33 = overlayA.getBitmap(33_333L)
        assertSame(bmp0, bmp33)
        assertEquals(gen0, bmp33.generationId)
        assertEquals(1, overlayA.redrawnFrames)

        // Frame at 1.0 s: speed (0 -> 48) and gear (1 -> 3) changed -> bitmap redrawn!
        val bmp1s = overlayA.getBitmap(1_000_000L)
        val gen1s = bmp1s.generationId
        assertNotEquals(gen0, gen1s)
        assertEquals(2, overlayA.redrawnFrames)

        // Frame at 2.0 s: battery voltage (12.5 V -> 14.1 V) changed -> bitmap redrawn!
        val bmp2s = overlayA.getBitmap(2_000_000L)
        assertNotEquals(gen1s, bmp2s.generationId)
        assertEquals(3, overlayA.redrawnFrames)
        assertEquals(4, overlayA.evaluatedFrames)

        // Second export pass with a different layout and +500 ms HUD delay leaves original.mp4 hash untouched.
        val delayedLayout = HudLayout()
            .addWidget(requireNotNull(catalog.signal("u368.10.speed")), isPortrait = false, id = "only-speed")
            .withSyncDelay(500L)
        val overlayB = HudBitmapOverlay(reqA.copy(layoutSnapshot = delayedLayout), delayedLayout)
        overlayB.configure(Size(640, 360))
        // With +500 ms HUD delay, video t=1.2 s looks up journal t=0.7 s (still 0 km/h); t=1.6 s looks up 1.1 s (48 km/h).
        val delayedBefore = overlayB.getBitmap(1_200_000L).generationId
        assertEquals(delayedBefore, overlayB.getBitmap(1_400_000L).generationId)
        assertNotEquals(delayedBefore, overlayB.getBitmap(1_600_000L).generationId)
        overlayA.release()
        overlayB.release()
        assertArrayEquals(
            "original.mp4 hash unchanged after two layout passes",
            originalHash,
            sha256(files.video),
        )
    }

    @Test
    fun `stream copy reports completion and cancellation leaves original video intact`() {
        val (files, _) = createFixtureTrip()
        val originalHash = sha256(files.video)

        val out1 = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        files.video.inputStream().use { input ->
            TripExporter.copyWithProgress(input, out1, files.video.length(), progress::add)
        }
        assertArrayEquals(files.video.readBytes(), out1.toByteArray())
        assertEquals(100, progress.last())

        var cancelled = false
        try {
            files.video.inputStream().use { input ->
                TripExporter.copyWithProgress(input, ByteArrayOutputStream(), files.video.length(), {}) {
                    throw IOException("cancelled")
                }
            }
        } catch (_: IOException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertArrayEquals(
            "original.mp4 hash unchanged after copy and cancellation",
            originalHash,
            sha256(files.video),
        )
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `hud bitmap overlay animates ephemeral fade frames and caches steady on and off states`() {
        val (files, manifest) = createFixtureTrip()
        fun turnFrame(on: Boolean) = U368Fixture.status.copyOf().also {
            val mask = 1 shl 1 // left_turn
            it[13] = if (on) ((it[13].toInt() or mask).toByte()) else ((it[13].toInt() and mask.inv()).toByte())
            Checksum.apply(it)
        }
        val header = JournalHeader("ronin_u368", catalog.id, catalog.revision, monoStartNs = 1_000_000_000L, 0L)
        val journal = Journal(
            header = header,
            records = listOf(
                LinkRecord(0, true),
                FrameRecord(0, turnFrame(false)),
                FrameRecord(1_000_000, turnFrame(true)),
                FrameRecord(2_000_000, turnFrame(false)),
                EndRecord(4_000_000),
            ),
            complete = true,
            skippedLines = 0,
        )
        val timeline = TripTimeline.build(journal, catalog)
        val leftTurn = requireNotNull(catalog.signal("u368.11.left_turn"))
        val layout = HudLayout()
            .addWidget(leftTurn, isPortrait = false, presentation = Presentation.EPHEMERAL, id = "eph-turn")

        val overlay = HudBitmapOverlay(TripExportRequest(files, manifest, catalog, journal, timeline, layout))
        overlay.configure(Size(320, 180))

        // Steady OFF at 0.2s and 0.5s: cached (1 redraw total)
        overlay.getBitmap(200_000L)
        overlay.getBitmap(500_000L)
        assertEquals(1, overlay.redrawnFrames)

        // Transition ON across 1.05s, 1.12s, 1.25s: redraws during fade-in!
        overlay.getBitmap(1_050_000L)
        overlay.getBitmap(1_120_000L)
        overlay.getBitmap(1_250_000L)
        assertEquals(4, overlay.redrawnFrames)

        // Steady ON at 1.6s: cached (still 4 redraws)
        overlay.getBitmap(1_600_000L)
        assertEquals(4, overlay.redrawnFrames)

        // Transition OFF across 2.08s and settled OFF at 2.30s: redraws fade-out then caches steady OFF
        overlay.getBitmap(2_080_000L)
        overlay.getBitmap(2_300_000L)
        overlay.getBitmap(2_600_000L)
        assertEquals(6, overlay.redrawnFrames)
        overlay.release()
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun `hud bitmap overlay redraws when lost-frame corner mark activates and skips when toggled off`() {
        val (files, manifest) = createFixtureTrip()
        val header = JournalHeader("ronin_u368", catalog.id, catalog.revision, monoStartNs = 1_000_000_000L, 0L)
        val journal = Journal(
            header = header,
            records = listOf(
                LinkRecord(0, true),
                FrameRecord(0, speedFrame(55)),
                EndRecord(6_000_000),
            ),
            complete = true,
            skippedLines = 0,
        )
        val timeline = TripTimeline.build(journal, catalog)
        val speed = requireNotNull(catalog.signal("u368.10.speed"))
        val layoutWithMark = HudLayout()
            .addWidget(speed, isPortrait = false, id = "spd")
        val layoutWithoutMark = layoutWithMark.withShowLostFrameWarning(false)

        val overlayOn = HudBitmapOverlay(TripExportRequest(files, manifest, catalog, journal, timeline, layoutWithMark))
        overlayOn.configure(Size(320, 180))
        overlayOn.getBitmap(500_000L) // fresh -> redraw 1
        overlayOn.getBitmap(2_000_000L) // still fresh -> cached
        assertEquals(1, overlayOn.redrawnFrames)
        overlayOn.getBitmap(3_500_000L) // overdue (>3.0s) -> corner warning mark activates -> redraw 2!
        overlayOn.getBitmap(4_000_000L) // still overdue -> cached
        assertEquals(2, overlayOn.redrawnFrames)
        overlayOn.release()

        val overlayOff = HudBitmapOverlay(
            TripExportRequest(files, manifest, catalog, journal, timeline, layoutWithoutMark),
        )
        overlayOff.configure(Size(320, 180))
        overlayOff.getBitmap(500_000L)
        overlayOff.getBitmap(3_500_000L) // mark disabled globally -> no redraw needed!
        assertEquals(1, overlayOff.redrawnFrames)
        overlayOff.release()
    }
}
