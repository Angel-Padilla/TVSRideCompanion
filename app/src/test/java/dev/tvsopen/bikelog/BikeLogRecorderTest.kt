package dev.tvsopen.bikelog

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.tvsopen.Nucleus
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.prefs.isBikeAutoLogEnabled
import dev.tvsopen.prefs.setBikeAutoLogEnabled
import dev.tvsopen.protocol.Checksum
import dev.tvsopen.protocol.FrameDropKind
import dev.tvsopen.protocol.FrameRejection
import dev.tvsopen.protocol.NtorqDriver
import dev.tvsopen.protocol.RoninU368Driver
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.GattStage
import dev.tvsopen.transport.ConnectionState
import dev.tvsopen.trip.U368Fixture
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [SCREENSHOT_SDK])
class BikeLogRecorderTest {
    private lateinit var tempDir: File
    private lateinit var prefs: RidePrefs
    private lateinit var scope: CoroutineScope

    private val bikeA = "aa:bb:cc:dd:4f:a2"
    private val bikeB = "11:22:33:44:55:66"

    @Before
    fun setUp() {
        Nucleus.init()
        tempDir = Files.createTempDirectory("bike-log-test").toFile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("tvsride", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = RidePrefs.load(app)
        prefs.autoLogBikes = emptySet()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        scope.cancel()
        prefs.autoLogBikes = emptySet()
        tempDir.deleteRecursively()
    }

    @Test
    fun `records only opted-in motorcycle from connect until disconnect and stores gzip on disk`() {
        val clock = FakeClock()
        val store = BikeLogStore(tempDir)
        val manager = BikeLogManager(store, prefs, scope, clock::monoNs, clock::wallMs)

        prefs.setBikeAutoLogEnabled(bikeA, true)
        assertTrue(prefs.isBikeAutoLogEnabled("AA:BB:CC:DD:4F:A2"))
        assertFalse(prefs.isBikeAutoLogEnabled(bikeB))

        // Unopted Bike B records nothing.
        manager.onConnectionChanged(ConnectionState.CONNECTED, VehicleModel.NTORQ_125_RACE, bikeB)
        assertNull(manager.activeLog.value)
        manager.onConnectionChanged(ConnectionState.DISCONNECTED, VehicleModel.NTORQ_125_RACE, bikeB)
        assertTrue(store.listSummaries().isEmpty())

        // Opted-in Bike A records automatically until disconnect.
        streamRoninSession(manager, clock)
        manager.onConnectionChanged(ConnectionState.DISCONNECTED, VehicleModel.RONIN_U368, bikeA)
        awaitSummaries(store, expected = 1)

        val summary = store.listSummaries().single()
        assertEquals("AA:BB:CC:DD:4F:A2", summary.address)
        assertEquals(42, summary.totalPackets)
        assertEquals(40, summary.acceptedPackets)
        assertEquals(2, summary.rejectedPackets)
        assertTrue(summary.complete)

        val gzFile = store.gzFile(summary.logId)
        assertTrue(isGzipped(gzFile.readBytes()))
        verifyDecompressedExports(gzFile)
    }

    @Test
    fun `exports decoded driver fields for non-catalog models and supports live toggle mid-connection`() {
        val clock = FakeClock()
        val store = BikeLogStore(tempDir)
        val manager = BikeLogManager(store, prefs, scope, clock::monoNs, clock::wallMs)
        val ntorq = NtorqDriver(VehicleModel.NTORQ_125_RACE)

        // Connect Bike B while disabled, then toggle ON live while connected.
        manager.onConnectionChanged(ConnectionState.CONNECTED, VehicleModel.NTORQ_125_RACE, bikeB)
        assertNull(manager.activeLog.value)
        prefs.setBikeAutoLogEnabled(bikeB, true)

        val sm1 = byteArrayOf(
            0x5A, 0x10, 48, 0x00, 0x03, 0xE8.toByte(), 0x04, 0x00, 0x00, 0x00,
            40, 0x00, 0x00, 0x00, 0x00, 0x00, 0x11, 0x94.toByte(), 0x00, 0xFF.toByte(),
        )
        manager.onAcceptedFrame(clock.monoNs + 500_000L, clock.wallMs + 500L, sm1, requireNotNull(ntorq.decode(sm1)))
        manager.stopActiveBlocking("disconnected")

        val ntorqSummary = store.listSummaries().single()
        val ntorqCsv = ByteArrayOutputStream().also {
            BikeLogExporter.exportDecompressed(store.gzFile(ntorqSummary.logId), BikeLogExportFormat.CSV, it)
        }.toByteArray().toString(StandardCharsets.UTF_8)
        assertTrue(ntorqCsv.lines().first().contains(",speed,"))
        assertTrue(ntorqCsv.lines().drop(1).single { ",packet,accepted," in it }.contains(",48,"))
    }

    @Test
    fun `recovers sync-flushed gzip log after sudden process kill without trailer or meta sidecar`() {
        val store = BikeLogStore(tempDir)
        val logId = "20261217-163500-000-ronin_u368-4fa2"
        val gzFile = store.gzFile(logId)
        val header = BikeLogHeader(
            logId = logId,
            address = "AA:BB:CC:DD:4F:A2",
            vehicle = "RONIN_U368",
            vehicleDisplayName = "TVS Ronin 225",
            catalogId = "ronin_u368",
            catalogRevision = 1,
            monoStartNs = 100_000_000L,
            wallStartMs = 1_760_000_000_000L,
        )
        FileOutputStream(gzFile).use { rawOut ->
            val gzip = GZIPOutputStream(rawOut, true)
            gzip.write((BikeLogCodec.encodeHeader(header) + "\n").toByteArray(StandardCharsets.UTF_8))
            val pkt = BikePacketRecord(
                tUs = 250_000L,
                wallMs = 1_760_000_000_250L,
                status = BikePacketStatus.ACCEPTED,
                dataId = 0x18,
                bytes = U368Fixture.engine,
            )
            gzip.write((BikeLogCodec.encodeRecord(pkt) + "\n").toByteArray(StandardCharsets.UTF_8))
            gzip.flush()
        }
        assertFalse(store.metaFile(logId).exists())

        val recovered = store.listSummaries().single()
        assertEquals(1, recovered.totalPackets)
        assertFalse(recovered.complete)
        assertTrue(store.metaFile(logId).isFile)

        val exportedJsonl = ByteArrayOutputStream().also {
            BikeLogExporter.exportDecompressed(gzFile, BikeLogExportFormat.JSONL, it)
        }.toByteArray().toString(StandardCharsets.UTF_8)
        assertEquals(2, exportedJsonl.trim().lines().size)
    }

    private fun streamRoninSession(manager: BikeLogManager, clock: FakeClock) {
        manager.onConnectionChanged(ConnectionState.CONNECTED, VehicleModel.RONIN_U368, bikeA)
        manager.onGattStage(clock.monoNs, clock.wallMs, GattStage.SUBSCRIBED, "notify ready")
        val speedBytes = U368Fixture.speed.copyOf().also { b ->
            b[2] = 64.toByte()
            b[16] = 0x14
            b[17] = 0x5A
            b[18] = Checksum.compute(b)
        }
        val decodedSpeed = requireNotNull(RoninU368Driver.decode(speedBytes))
        repeat(40) { idx ->
            clock.advanceMs(50L)
            manager.onAcceptedFrame(clock.monoNs, clock.wallMs, speedBytes, decodedSpeed)
            if (idx == 5) {
                val ack = ByteArray(20).also { it[0] = 0x5B; it[1] = 0x42; it[19] = 0xFF.toByte() }
                val rej = FrameRejection(FrameDropKind.NON_TELEMETRY_START, 20, "5B 42 00 00", "cluster ack 5B 42")
                manager.onRejectedFrame(clock.monoNs + 1_000_000L, clock.wallMs + 1L, ack, rej)
            }
            if (idx == 10) {
                val challenge = ByteArray(20).also { it[0] = 0x9A.toByte(); it[1] = 0xF2.toByte() }
                manager.onChallengeFrame(clock.monoNs + 2_000_000L, clock.wallMs + 2L, challenge)
            }
        }
        clock.advanceMs(100L)
    }

    private fun verifyDecompressedExports(gzFile: File) {
        val rawDiskBytes = gzFile.readBytes()
        val jsonlBytes = ByteArrayOutputStream().also {
            BikeLogExporter.exportDecompressed(gzFile, BikeLogExportFormat.JSONL, it)
        }.toByteArray()
        assertFalse(isGzipped(jsonlBytes))
        assertTrue(rawDiskBytes.size * 2 < jsonlBytes.size)

        val firstAccepted = jsonlBytes.toString(StandardCharsets.UTF_8).trim().lines()
            .map(::JSONObject)
            .first { it.optString("type") == "packet" && it.optString("status") == "accepted" }
        assertEquals(64, firstAccepted.getJSONObject("signals").getInt("u368.10.speed"))
        assertEquals(5210, firstAccepted.getJSONObject("signals").getInt("u368.10.rpm"))

        val csvLines = ByteArrayOutputStream().also {
            BikeLogExporter.exportDecompressed(gzFile, BikeLogExportFormat.CSV, it)
        }.toByteArray().toString(StandardCharsets.UTF_8).trim().lines()
        val headers = csvLines.first().split(',')
        val firstRow = csvLines.drop(1).first { ",packet,accepted," in it }.split(',')
        assertEquals("64", firstRow[headers.indexOf("u368.10.speed")])
        assertEquals("5210", firstRow[headers.indexOf("u368.10.rpm")])
        assertTrue(csvLines.any { "cluster ack 5B 42" in it })
        assertTrue(csvLines.any { ",packet,challenge," in it })

        val jsonRoot = JSONObject(
            ByteArrayOutputStream().also {
                BikeLogExporter.exportDecompressed(gzFile, BikeLogExportFormat.JSON, it)
            }.toByteArray().toString(StandardCharsets.UTF_8),
        )
        assertEquals(BikeLogExporter.JSON_FORMAT_ID, jsonRoot.getString("format"))
        assertEquals(42, jsonRoot.getJSONArray("packets").length())
    }

    private fun isGzipped(bytes: ByteArray): Boolean =
        bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0x1F && (bytes[1].toInt() and 0xFF) == 0x8B

    private fun awaitSummaries(store: BikeLogStore, expected: Int) {
        val deadline = System.currentTimeMillis() + 2_000L
        while (store.listSummaries().size < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertEquals(expected, store.listSummaries().size)
    }

    private class FakeClock {
        var monoNs: Long = 1_000_000_000L
        var wallMs: Long = 1_760_000_000_000L

        fun advanceMs(ms: Long) {
            monoNs += ms * 1_000_000L
            wallMs += ms
        }
    }
}
