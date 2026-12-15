package dev.tvsopen.trip

import java.io.File
import java.nio.file.Files
import java.util.TimeZone
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripStoreTest {
    private val root: File = Files.createTempDirectory("trips").toFile()
    private val store = TripStore(root)

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun manifest(id: String, created: Long = 1_000L, state: CaptureState = CaptureState.PREPARING) =
        TripManifest(
            id = id,
            vehicle = "ronin_u368",
            catalogId = "ronin_u368",
            catalogRevision = 1,
            createdWallMs = created,
            state = state,
            audioRequested = false,
        )

    @Test
    fun `a full manifest survives the json round trip`() {
        val m = manifest("trip-a").copy(
            state = CaptureState.READY,
            audioRequested = true,
            requestedQuality = "2160p",
            requestedFps = 60,
            anchors = SyncAnchors(
                recordRequestMonoNs = 10,
                startEventMonoNs = 20,
                finalizeEventMonoNs = 30,
                status = listOf(VideoZeroEstimate.Observation(25, 5), VideoZeroEstimate.Observation(40, 19)),
                videoZeroMonoNs = 21,
            ),
            video = VideoInfo(1920, 1080, 90, 12_345_678, hasAudio = true, firstVideoSampleUs = 0),
            rideSummaryId = "1797000000000",
            telemetryFrames = 0,
            telemetryDiagnostic = "subscribed, 0 BLE notifications received from bike",
            error = "note",
        )
        assertEquals(m, TripManifestCodec.decode(TripManifestCodec.encode(m)))
    }

    @Test
    fun `a manifest without a catalog or video round trips with nulls`() {
        val m = manifest("trip-b").copy(catalogId = null, catalogRevision = null)
        assertEquals(m, TripManifestCodec.decode(TripManifestCodec.encode(m)))
        assertNull(TripManifestCodec.decode("{not json"))
        assertNull(TripManifestCodec.decode("{\"id\":\"x\"}"))
    }

    @Test
    fun `create, save, list newest first, and delete`() {
        val older = store.create(manifest("trip-old", created = 1_000))
        val newer = store.create(manifest("trip-new", created = 2_000))
        newer.video.writeBytes(ByteArray(100))
        older.telemetry.writeText("{}\n")
        store.save(newer, manifest("trip-new", created = 2_000, state = CaptureState.READY))

        val list = store.list()
        assertEquals(listOf("trip-new", "trip-old"), list.map { it.manifest.id })
        assertEquals(CaptureState.READY, list[0].manifest.state)
        assertTrue("size counts the clip", list[0].sizeBytes >= 100)
        assertFalse("no temp file left", File(newer.dir, "trip.json.tmp").exists())

        assertTrue(store.delete("trip-old"))
        assertFalse(older.dir.exists())
        assertEquals(listOf("trip-new"), store.list().map { it.manifest.id })
    }

    @Test
    fun `directories without a readable manifest are not listed`() {
        File(root, "stray").mkdirs()
        File(root, "broken").mkdirs()
        File(root, "broken/trip.json").writeText("{")
        assertTrue(store.list().isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `ids cannot escape the store`() {
        store.files("../outside")
    }

    @Test
    fun `trips left mid-capture by a dead process become interrupted`() {
        store.create(manifest("trip-rec", state = CaptureState.RECORDING))
        store.create(manifest("trip-fin", state = CaptureState.FINALIZING))
        store.create(manifest("trip-ok", state = CaptureState.READY))

        val changed = store.recoverInterrupted()

        assertEquals(setOf("trip-rec", "trip-fin"), changed.map { it.manifest.id }.toSet())
        val states = store.list().associate { it.manifest.id to it.manifest.state }
        assertEquals(CaptureState.INTERRUPTED, states["trip-rec"])
        assertEquals(CaptureState.INTERRUPTED, states["trip-fin"])
        assertEquals(CaptureState.READY, states["trip-ok"])
        assertTrue(store.recoverInterrupted().isEmpty())
    }

    @Test
    fun `new ids carry the local start time and are valid store ids`() {
        val id = TripStore.newId(0L, TimeZone.getTimeZone("America/Mexico_City"), Random(1))
        assertTrue(id, id.matches(Regex("trip-19691231-180000-[0-9a-z]{4}")))
        store.files(id)
    }

    @Test
    fun `capture space check enforces working floor even before trips directory exists`() {
        val uncreatedStore = TripStore(File(root, "uncreated/nested"))
        assertTrue(uncreatedStore.hasCaptureSpace(TripStore.MIN_CAPTURE_FREE_BYTES))
        assertFalse(uncreatedStore.hasCaptureSpace(TripStore.MIN_CAPTURE_FREE_BYTES - 1))
        assertTrue("uses ancestor partition before root exists", uncreatedStore.hasCaptureSpace())
    }
}
