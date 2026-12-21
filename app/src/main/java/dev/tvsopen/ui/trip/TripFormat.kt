package dev.tvsopen.ui.trip

import dev.tvsopen.session.GattStage
import dev.tvsopen.session.LinkDiagnosticsSnapshot
import dev.tvsopen.session.Telemetry
import dev.tvsopen.session.TelemetryHealth
import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.FrameRecord
import dev.tvsopen.trip.GpsRecord
import dev.tvsopen.trip.Journal
import dev.tvsopen.trip.SyncReport
import dev.tvsopen.trip.TripCaptureController
import dev.tvsopen.trip.TripCaptureMode
import dev.tvsopen.trip.TripManifest
import dev.tvsopen.trip.TripVideoQuality
import java.util.Locale
import kotlin.math.roundToLong

/** Text for the Trip Record screens. Pure, so it is tested on the JVM. */
@Suppress("TooManyFunctions") // pure formatting helpers for trip capture, diagnostics, and review
internal object TripFormat {
    private const val NANOS_PER_SECOND = 1_000_000_000L
    private const val MICROS_PER_SECOND = 1_000_000L
    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 3_600L
    private const val KIB = 1024.0
    private const val NONE = "—"
    const val IDLE_HOME_SUBTITLE = "Film the ride and keep its telemetry for a HUD"
    private const val STALL_FLOOR_SEC = 3L
    private const val STATIC_STREAK_WARN = 20L
    private const val DECIVOLTS = 10.0
    private const val BYTE_MASK = 0xFF

    /** `mm:ss`, or `h:mm:ss` from an hour. */
    fun elapsed(nanos: Long): String = clock(nanos.coerceAtLeast(0) / NANOS_PER_SECOND)

    fun durationUs(us: Long?): String = us?.let { clock(it.coerceAtLeast(0) / MICROS_PER_SECOND) } ?: NONE

    private fun clock(totalSeconds: Long): String {
        val h = totalSeconds / SECONDS_PER_HOUR
        val m = totalSeconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
        val s = totalSeconds % SECONDS_PER_MINUTE
        return if (h > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", m, s)
        }
    }

    fun size(bytes: Long): String {
        val mb = bytes / KIB / KIB
        return if (mb >= KIB) {
            String.format(Locale.ROOT, "%.1f GB", mb / KIB)
        } else {
            String.format(Locale.ROOT, "%.1f MB", mb)
        }
    }

    /** The telemetry badge: video records either way, telemetry only with fresh frames. */
    fun vehicleStatus(connected: Boolean, receiving: Boolean): String = when {
        receiving -> "Receiving telemetry"
        connected -> "Connected · waiting for data"
        else -> "Waiting for vehicle"
    }

    fun state(state: CaptureState): String = when (state) {
        CaptureState.PREPARING -> "Preparing"
        CaptureState.RECORDING -> "Recording"
        CaptureState.FINALIZING -> "Saving"
        CaptureState.READY -> "Ready"
        CaptureState.INTERRUPTED -> "Interrupted"
        CaptureState.FAILED -> "Failed"
    }

    /** Subtitle shown on the Home screen's Trip Record card. */
    fun homeCardSubtitle(phase: TripCaptureController.Phase, recordedNanos: Long): String = when (phase) {
        TripCaptureController.Phase.IDLE -> IDLE_HOME_SUBTITLE
        TripCaptureController.Phase.STARTING -> "Starting recording…"
        TripCaptureController.Phase.RECORDING -> "Recording in background · ${elapsed(recordedNanos)}"
        TripCaptureController.Phase.FINALIZING -> "Saving recording…"
    }

    /** Brief dim caption shown on tap while in-app screen blackout is active. */
    fun blackoutStatus(recordedNanos: Long, qualitySummary: String): String =
        "${elapsed(recordedNanos)} · $qualitySummary · Recording"

    /** Metadata summary line for a saved recording row. */
    fun recordingMeta(manifest: TripManifest, sizeBytes: Long): String {
        val isLogOnly = manifest.mode == TripCaptureMode.LOG_ONLY && manifest.video == null
        val modeTag = "Trip log".takeIf { isLogOnly }
        val durText = durationUs(manifest.video?.durationUs ?: manifest.durationUs)
        val dimensions = if (isLogOnly) {
            null
        } else {
            manifest.video?.let { "${it.width}×${it.height}" }
                ?: manifest.requestedQuality?.let { TripVideoQuality.fromId(it).shortLabel }
        }
        val fpsLabel = manifest.requestedFps?.takeIf { !isLogOnly }?.let { "$it fps" }
        val framesLabel = manifest.telemetryFrames?.let { "$it frames" }
        return listOfNotNull(
            state(manifest.state),
            modeTag,
            durText,
            dimensions,
            fpsLabel,
            framesLabel,
            size(sizeBytes),
            "audio".takeIf { manifest.video?.hasAudio == true },
        ).joinToString(" · ")
    }

    /** Sync spike numbers for the saved-trip summary. */
    fun sync(report: SyncReport): String = listOf(
        "startup" to report.startupMs,
        "start event" to report.startEventLagMs,
        "spread" to report.earlySpreadMs,
        "drift" to report.driftMs,
    ).joinToString(" · ") { (label, ms) -> "$label ${ms?.let { "${it.roundToLong()} ms" } ?: NONE}" }

    /** One-line live link + frame reception headline for the Capture screen. */
    fun liveTelemetryHeadline(diag: LinkDiagnosticsSnapshot, nowMs: Long): String =
        when (diag.health(nowMs)) {
            TelemetryHealth.DISCONNECTED ->
                diag.lastSetupFailure?.let { "Disconnected · last failure: $it" } ?: "Waiting for vehicle"
            TelemetryHealth.SETTING_UP -> settingUpHeadline(diag.stage)
            TelemetryHealth.SETUP_FAILED ->
                "Link setup failed · ${diag.stageDetail ?: diag.stage.name}"
            TelemetryHealth.WAITING_FOR_PACKETS ->
                "Connected & subscribed · 0 packets from bike"
            TelemetryHealth.PACKETS_REJECTED ->
                "Connected · ${diag.rawInboundCount} pkts, 0 valid (${diag.lastRejection?.summary ?: "ignored"})"
            TelemetryHealth.PARTIAL_STREAM ->
                "Partial telemetry · missing ${LinkDiagnosticsSnapshot.formatFrameIds(diag.missingCoreFamilies())} " +
                    "(${diag.acceptedCount} frames)"
            TelemetryHealth.RECEIVING ->
                String.format(
                    Locale.ROOT,
                    "Receiving telemetry · %d frames (%.1f/s)",
                    diag.acceptedCount,
                    diag.framesPerSecond(nowMs),
                )
            TelemetryHealth.STALLED ->
                "Telemetry stalled · ${diag.secondsSinceLastValid(nowMs) ?: 0}s ago (${diag.acceptedCount} frames)"
        }

    private fun settingUpHeadline(stage: GattStage): String = when (stage) {
        GattStage.CONNECTING -> "Connecting to vehicle…"
        GattStage.GATT_CONNECTED -> "GATT connected · awaiting MTU / discovery…"
        GattStage.DISCOVERING_SERVICES -> "GATT connected · discovering services…"
        GattStage.SUBSCRIBING -> "GATT connected · enabling notifications…"
        else -> "Setting up link…"
    }

    /** Warning shown when the link is active or failed and recording right now would capture 0 or partial stats. */
    fun preRecordWarning(diag: LinkDiagnosticsSnapshot, nowMs: Long): String? =
        when (diag.health(nowMs)) {
            TelemetryHealth.RECEIVING -> null
            TelemetryHealth.DISCONNECTED ->
                diag.lastSetupFailure?.let { "Last BLE setup failed ($it). Video will record without HUD stats." }
            TelemetryHealth.SETTING_UP ->
                "BLE setup still in progress — wait for incoming frames before recording."
            TelemetryHealth.SETUP_FAILED ->
                "Notification subscription failed — no telemetry frames can arrive on this link."
            TelemetryHealth.WAITING_FOR_PACKETS ->
                "Connected, 0 frames received — stats will be empty unless the bike starts streaming."
            TelemetryHealth.PACKETS_REJECTED ->
                "Packets arriving (${diag.rawInboundCount}), 0 decoded — tap Details to inspect rejected frames."
            TelemetryHealth.PARTIAL_STREAM ->
                "Only ${diag.familyBreakdownText()} received — missing " +
                    "${LinkDiagnosticsSnapshot.formatFrameIds(diag.missingCoreFamilies())} " +
                    "(speed/RPM/gear will stay $NONE)."
            TelemetryHealth.STALLED ->
                "No valid telemetry in ${diag.secondsSinceLastValid(nowMs) ?: STALL_FLOOR_SEC}s — stream stalled."
        }

    /** Viewfinder badge text while recording, surfacing frame count, rate, or zero/partial cause on the go. */
    fun recordingOverlayText(
        elapsedNanos: Long,
        clipFrames: Int,
        clipRejected: Long,
        diag: LinkDiagnosticsSnapshot,
        nowMs: Long,
    ): String {
        val time = elapsed(elapsedNanos)
        val health = diag.health(nowMs)
        return when {
            health == TelemetryHealth.RECEIVING && clipFrames > 0 ->
                String.format(Locale.ROOT, "%s · %d frames (%.1f/s)", time, clipFrames, diag.framesPerSecond(nowMs))
            health == TelemetryHealth.PARTIAL_STREAM && clipFrames > 0 ->
                "$time · $clipFrames frames · PARTIAL " +
                    "(no ${LinkDiagnosticsSnapshot.formatFrameIds(diag.missingCoreFamilies())})"
            clipFrames > 0 ->
                "$time · $clipFrames frames · STALLED ${diag.secondsSinceLastValid(nowMs) ?: STALL_FLOOR_SEC}s"
            clipRejected > 0L ->
                "$time · 0 VALID FRAMES ($clipRejected ignored: ${diag.lastRejection?.summary ?: "non-telemetry"})"
            else -> zeroClipFramesText(time, diag)
        }
    }

    private fun zeroClipFramesText(time: String, diag: LinkDiagnosticsSnapshot): String = when (diag.stage) {
        GattStage.DISCONNECTED -> "$time · 0 FRAMES (vehicle disconnected)"
        GattStage.SUBSCRIBED -> "$time · 0 FRAMES (subscribed · no bike data)"
        else -> "$time · 0 FRAMES (${diag.stageDetail ?: diag.stage.name.lowercase()})"
    }

    /** Compact live readings strip once at least one telemetry frame has arrived; null otherwise. */
    fun liveReadingsLine(telemetry: Telemetry): String? {
        if (telemetry.lastFrameAt <= 0L) return null
        val spd = telemetry.speedKmh?.toString() ?: NONE
        val rpm = telemetry.engineRpm?.toString() ?: NONE
        val gear = telemetry.gearPosition?.toString() ?: NONE
        val batt = telemetry.batteryVoltage?.let { String.format(Locale.ROOT, "%.1f V", it / DECIVOLTS) } ?: NONE
        val temp = telemetry.engineTempC?.let { "$it°C" } ?: NONE
        return "Live: Spd $spd km/h · RPM $rpm · Gear $gear · Batt $batt · Temp $temp"
    }

    /** Per-family inbound counter line once valid packets arrive, flagging long identical streaks. */
    fun liveFamiliesLine(diag: LinkDiagnosticsSnapshot): String? {
        if (diag.acceptedCount <= 0L) return null
        val streakNote = if (diag.unchangedStreak >= STATIC_STREAK_WARN) {
            " · static x${diag.unchangedStreak}"
        } else {
            ""
        }
        return "Frames: ${diag.familyBreakdownText()}$streakNote"
    }

    /** Saved-trip diagnostic line for Recordings rows and the LastTrip card. */
    fun savedTelemetryIssue(frames: Int?, diagnostic: String?): String? {
        val note = diagnostic ?: return null
        return if ((frames ?: 0) == 0) "No telemetry: $note" else "Telemetry warning: $note"
    }

    /** Subtitle under the Phone GPS speed toggle in the Capture settings drawer. */
    fun gpsCaptureSubtitle(enabled: Boolean, clipGpsFixes: Int, liveGpsSpeedKmh: Double?): String = when {
        !enabled -> "Off · real ground speed will not be recorded"
        clipGpsFixes > 0 && liveGpsSpeedKmh != null ->
            String.format(Locale.ROOT, "Recording · %d fixes · %.1f km/h", clipGpsFixes, liveGpsSpeedKmh)
        clipGpsFixes > 0 -> "Recording · $clipGpsFixes fixes"
        else -> "Records real ground speed for HUD overlay"
    }

    /** Review header banner explaining why a clip has no or partial HUD stats (works on older clips too). */
    fun reviewTelemetryIssue(manifest: TripManifest?, journal: Journal?): String? {
        val counts = journal?.let(::countJournalFamilies)
        val totalFrames = counts?.values?.sum() ?: manifest?.telemetryFrames
        val gpsFixes = journal?.records?.count { it is GpsRecord } ?: 0
        val persisted = manifest?.telemetryDiagnostic
        val missing = counts?.takeIf { it.isNotEmpty() }?.let { map ->
            LinkDiagnosticsSnapshot.CORE_RIDE_FAMILIES.filter { (map[it] ?: 0) == 0 }
        }.orEmpty()
        return when {
            totalFrames == 0 && gpsFixes > 0 ->
                "No vehicle BLE frames ($gpsFixes Phone GPS fixes available)"
            totalFrames == 0 -> {
                val reason = persisted?.let { " ($it)" }.orEmpty()
                "No telemetry frames recorded in this clip$reason"
            }
            persisted != null -> "Telemetry warning: $persisted"
            missing.isNotEmpty() && counts != null ->
                "Partial telemetry: missing ${LinkDiagnosticsSnapshot.formatFrameIds(missing)} " +
                    "(recorded ${LinkDiagnosticsSnapshot.formatFamilyCounts(counts)})"
            else -> null
        }
    }

    private fun countJournalFamilies(journal: Journal): Map<Int, Int> {
        val counts = LinkedHashMap<Int, Int>()
        for (record in journal.records) {
            if (record is FrameRecord && record.bytes.size >= 2) {
                val id = record.bytes[1].toInt() and BYTE_MASK
                counts[id] = (counts[id] ?: 0) + 1
            }
        }
        return counts
    }
}
