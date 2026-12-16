package dev.tvsopen.trip

import dev.tvsopen.protocol.Checksum
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.protocol.SignalKind
import dev.tvsopen.ui.trip.SignalCategory
import dev.tvsopen.ui.trip.SignalKindFilter
import dev.tvsopen.ui.trip.classifySignalCategory
import dev.tvsopen.ui.trip.filterCatalogSignals
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripDataframeExporterTest {
    private val catalog = RoninU368Signals.catalog

    private fun sampleJournal(): Pair<TripManifest, Journal> {
        val manifest = TripManifest(
            id = "trip-df",
            vehicle = "ronin_u368",
            catalogId = catalog.id,
            catalogRevision = catalog.revision,
            createdWallMs = 1_700_000_000_000L,
            state = CaptureState.READY,
            audioRequested = false,
            anchors = SyncAnchors(videoZeroMonoNs = 1_500_000_000L),
        )
        val header = JournalHeader(
            vehicle = "ronin_u368",
            catalogId = catalog.id,
            catalogRevision = catalog.revision,
            monoStartNs = 1_000_000_000L,
            wallStartMs = 1_700_000_000_000L,
        )
        val speed48 = U368Fixture.speed.copyOf().also {
            it[2] = 48
            Checksum.apply(it)
        }
        val statusTurnLeft = U368Fixture.status.copyOf().also {
            it[5] = 3 // Gear 3
            it[13] = (it[13].toInt() or (1 shl 1)).toByte() // left_turn ON
            Checksum.apply(it)
        }
        val journal = Journal(
            header = header,
            records = listOf(
                LinkRecord(0L, true),
                FrameRecord(500_000L, speed48),
                GapRecord(800_000L, dropped = 2),
                FrameRecord(1_000_000L, statusTurnLeft),
                FrameRecord(1_500_000L, U368Fixture.engine),
                EndRecord(2_000_000L),
            ),
            complete = true,
            skippedLines = 0,
        )
        return manifest to journal
    }

    @Test
    fun `csv export writes header and populates per-frame signal columns aligned to video time`() {
        val (manifest, journal) = sampleJournal()
        val csv = StringBuilder()
        val count = TripDataframeExporter.writeCsv(csv, manifest, journal, catalog, hudDelayMs = 0L)
        assertEquals(3, count)
        assertEquals("trip-df-dataframes.csv", TripDataframeExporter.suggestedFileName("trip-df", DataframeFormat.CSV))

        val lines = csv.toString().trimEnd().lines()
        assertEquals(4, lines.size) // header + 3 frame rows
        val headers = lines[0].split(',')
        val speedCol = headers.indexOf("u368.10.speed")
        val gearCol = headers.indexOf("u368.11.gear")
        val leftTurnCol = headers.indexOf("u368.11.left_turn")
        val batteryCol = headers.indexOf("u368.18.battery_voltage")
        assertTrue(speedCol >= 6 && gearCol >= 6 && leftTurnCol >= 6 && batteryCol >= 6)

        // Row 0: 5A 10 at journal 500_000 us -> video_time_ms = 0.0 (videoZero is +500ms after monoStart)
        val row0 = lines[1].split(',')
        assertEquals("0", row0[0])
        assertEquals("500000", row0[1])
        assertEquals("0.0", row0[2])
        assertEquals("5A 10", row0[4])
        assertEquals("48", row0[speedCol])
        assertEquals("", row0[gearCol]) // 5A 11 signal stays empty on a 5A 10 row

        // Row 1: 5A 11 at journal 1_000_000 us -> video_time_ms = 500.0, gear=3, left_turn=1
        val row1 = lines[2].split(',')
        assertEquals("500.0", row1[2])
        assertEquals("5A 11", row1[4])
        assertEquals("3", row1[gearCol])
        assertEquals("1", row1[leftTurnCol])
        assertEquals("", row1[speedCol])

        // Row 2: 5A 18 at journal 1_500_000 us -> video_time_ms = 1000.0, battery_voltage=12.5
        val row2 = lines[3].split(',')
        assertEquals("1000.0", row2[2])
        assertEquals("5A 18", row2[4])
        assertEquals("12.5", row2[batteryCol])
    }

    @Test
    fun `json export produces valid structured document with metadata events and typed signal values`() {
        val (manifest, journal) = sampleJournal()
        val jsonText = StringBuilder()
        val count = TripDataframeExporter.writeJson(jsonText, manifest, journal, catalog, hudDelayMs = 100L)
        assertEquals(3, count)
        assertEquals(
            "trip-df-dataframes.json",
            TripDataframeExporter.suggestedFileName("trip-df", DataframeFormat.JSON),
        )

        val root = JSONObject(jsonText.toString())
        assertEquals(TripDataframeExporter.JSON_FORMAT_ID, root.getString("format"))
        assertEquals("trip-df", root.getString("tripId"))
        assertEquals(3, root.getInt("frameCount"))
        assertEquals(2, root.getInt("droppedFrames"))
        assertEquals(100L, root.getLong("hudDelayMs"))

        val events = root.getJSONArray("events")
        assertEquals(3, events.length()) // link, gap, end
        assertEquals("gap", events.getJSONObject(1).getString("type"))
        assertEquals(2, events.getJSONObject(1).getInt("dropped"))

        val frames = root.getJSONArray("frames")
        assertEquals(3, frames.length())
        val f0 = frames.getJSONObject(0)
        assertEquals("5A 10", f0.getString("frameFamily"))
        assertEquals(48, f0.getJSONObject("signals").getInt("u368.10.speed"))

        val f1 = frames.getJSONObject(1)
        assertEquals("5A 11", f1.getString("frameFamily"))
        assertTrue(f1.getJSONObject("signals").getBoolean("u368.11.left_turn"))
        assertFalse(f1.getJSONObject("signals").getBoolean("u368.11.right_turn"))

        val f2 = frames.getJSONObject(2)
        assertEquals(12.5, f2.getJSONObject("signals").getDouble("u368.18.battery_voltage"), 1e-6)
    }

    @Test
    fun `signal picker filters by combinable value or boolean kind and motor lights trips gps logs categories`() {
        val allSignals = filterCatalogSignals(catalog, query = "  ")
        assertEquals(catalog.signals.size, allSignals.size)
        // Decoded non-log signals appear ahead of raw/diagnostic logs in the default All view.
        assertEquals(SignalCategory.MOTOR, classifySignalCategory(allSignals.first()))
        assertEquals(SignalCategory.LOGS, classifySignalCategory(allSignals.last()))

        val turnSignals = filterCatalogSignals(catalog, query = "turn")
        assertTrue(turnSignals.map { it.id }.containsAll(listOf("u368.11.left_turn", "u368.11.right_turn")))

        val engineTemps5a18 = filterCatalogSignals(catalog, query = "temp 5a18")
        assertEquals(listOf("u368.18.intake_temp", "u368.18.engine_temp"), engineTemps5a18.map { it.id })

        val motorValues = filterCatalogSignals(
            catalog = catalog,
            query = "",
            kindFilter = SignalKindFilter.VALUE,
            categoryFilter = SignalCategory.MOTOR,
        )
        assertTrue(motorValues.map { it.id }.containsAll(listOf("u368.10.speed", "u368.10.rpm", "u368.11.gear")))
        assertTrue(motorValues.none { it.kind == SignalKind.FLAG })

        val lightBooleans = filterCatalogSignals(
            catalog = catalog,
            query = "",
            kindFilter = SignalKindFilter.BOOLEAN,
            categoryFilter = SignalCategory.LIGHTS,
        )
        assertTrue(lightBooleans.map { it.id }.containsAll(listOf("u368.11.left_turn", "u368.11.high_beam")))
        assertTrue(lightBooleans.all { it.kind == SignalKind.FLAG })

        val logBooleans = filterCatalogSignals(
            catalog = catalog,
            query = "",
            kindFilter = SignalKindFilter.BOOLEAN,
            categoryFilter = SignalCategory.LOGS,
        )
        assertTrue(logBooleans.map { it.id }.containsAll(listOf("u368.11.can_error", "u368.11.tps_error")))

        val booleans = filterCatalogSignals(catalog, query = "", kindFilter = SignalKindFilter.BOOLEAN)
        assertEquals(31, booleans.size)

        val none = filterCatalogSignals(catalog, query = "hyperdrive_warp")
        assertTrue(none.isEmpty())

        // Phone GPS signals merge cleanly under SignalCategory.GPS and search queries.
        val gpsCategory = filterCatalogSignals(
            catalog = catalog,
            query = "",
            extraSignals = PhoneGpsSignals.signals,
            categoryFilter = SignalCategory.GPS,
        )
        assertTrue(gpsCategory.map { it.id }.containsAll(listOf(PhoneGpsSignals.GPS_SPEED_ID, "gps.minimap")))
    }

    @Test
    fun `csv and json exports include recorded gps fixes and speed in kmh`() {
        val (manifest, baseJournal) = sampleJournal()
        val gpsFix = GpsRecord(
            tUs = 1_250_000L,
            latitude = 19.432608,
            longitude = -99.133209,
            speedMps = 20.0f, // 72.0 km/h
            bearingDeg = 90.0f,
            altitudeM = 2240.0,
            accuracyM = 3.2f,
        )
        val journal = baseJournal.copy(
            records = listOf(baseJournal.records.first(), gpsFix) + baseJournal.records.drop(1),
        )

        val jsonOut = StringBuilder()
        assertEquals(4, TripDataframeExporter.writeJson(jsonOut, manifest, journal, catalog))
        val root = JSONObject(jsonOut.toString())
        assertEquals(1, root.getInt("gpsFixCount"))
        val exportedFix = root.getJSONArray("gpsFixes").getJSONObject(0)
        assertEquals(72.0, exportedFix.getDouble("speedKmh"), 1e-3)

        val csvOut = StringBuilder()
        assertEquals(4, TripDataframeExporter.writeCsv(csvOut, manifest, journal, catalog))
        val lines = csvOut.toString().trimEnd().lines()
        val headers = lines[0].split(',')
        val gpsSpeedCol = headers.indexOf("gps.speed")
        val gpsRow = lines[1].split(',')
        assertEquals("GPS", gpsRow[4])
        assertEquals("72.0", gpsRow[gpsSpeedCol])
    }
}
