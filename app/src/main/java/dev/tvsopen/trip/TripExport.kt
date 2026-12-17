package dev.tvsopen.trip

import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.SignalCatalog
import java.io.File
import java.io.IOException
import kotlin.math.roundToLong
import org.json.JSONObject

/** Whether an export publishes the untouched original MP4 or renders the HUD over it. */
enum class ExportMode { ORIGINAL, WITH_HUD }

/** Lifecycle of a single export job snapshot. */
enum class ExportStatus { RUNNING, SUCCEEDED, CANCELLED, FAILED }

/**
 * Snapshot of an export job (`export.json`), capturing the exact [HudLayout]
 * (including [HudLayout.revision] and [HudLayout.hudDelayMs]) when started so
 * later editor edits never alter an in-flight export and an interrupted export
 * can be retried from its saved settings.
 */
data class ExportJobSnapshot(
    val jobId: String,
    val tripId: String,
    val mode: ExportMode,
    val layout: HudLayout,
    val status: ExportStatus,
    val progressPercent: Int = 0,
    val outputUri: String? = null,
    val error: String? = null,
    val startedWallMs: Long = 0L,
) {
    val layoutRevision: Int get() = layout.revision
    val hudDelayMs: Long get() = layout.hudDelayMs
}

object ExportJobStore {
    /** Minimum headroom above the source clip size before starting an export (32 MiB). */
    const val EXPORT_HEADROOM_BYTES = 32L * 1024L * 1024L

    fun requiredFreeBytes(sourceVideoBytes: Long): Long =
        sourceVideoBytes.coerceAtLeast(0L) + EXPORT_HEADROOM_BYTES

    fun hasExportSpace(
        files: TripFiles,
        usableBytes: Long = files.dir.usableSpace,
    ): Boolean = usableBytes >= requiredFreeBytes(files.video.length())

    @Throws(IOException::class)
    fun save(files: TripFiles, job: ExportJobSnapshot) =
        writeAtomic(files.exportJob, encode(job))

    fun load(files: TripFiles): ExportJobSnapshot? =
        files.exportJob.takeIf(File::isFile)?.let { runCatching { it.readText() }.getOrNull() }
            ?.let(::decode)

    /** Mark a job left in [ExportStatus.RUNNING] by process interruption as failed and retryable. */
    fun recoverIfInterrupted(files: TripFiles): ExportJobSnapshot? {
        val current = load(files)
        return if (current == null || current.status != ExportStatus.RUNNING) {
            current
        } else {
            cleanTempFiles(files)
            current.copy(
                status = ExportStatus.FAILED,
                error = current.error ?: "Export was interrupted before completion",
            ).also { runCatching { save(files, it) } }
        }
    }

    fun cleanTempFiles(files: TripFiles) {
        files.dir.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("export-") && it.name.endsWith(".tmp.mp4") }
            .forEach { it.delete() }
    }

    internal fun encode(job: ExportJobSnapshot): String = JSONObject()
        .put("jobId", job.jobId)
        .put("tripId", job.tripId)
        .put("mode", job.mode.name)
        .put("layout", JSONObject(HudLayoutCodec.encode(job.layout)))
        .put("status", job.status.name)
        .put("progressPercent", job.progressPercent)
        .putOpt("outputUri", job.outputUri)
        .putOpt("error", job.error)
        .put("startedWallMs", job.startedWallMs)
        .toString(2)

    internal fun decode(text: String): ExportJobSnapshot? = runCatching {
        val o = JSONObject(text)
        val layout = HudLayoutCodec.decode(o.getJSONObject("layout").toString()) ?: return@runCatching null
        ExportJobSnapshot(
            jobId = o.getString("jobId"),
            tripId = o.getString("tripId"),
            mode = ExportMode.valueOf(o.getString("mode")),
            layout = layout,
            status = ExportStatus.valueOf(o.getString("status")),
            progressPercent = o.optInt("progressPercent", 0),
            outputUri = if (o.has("outputUri") && !o.isNull("outputUri")) o.getString("outputUri") else null,
            error = if (o.has("error") && !o.isNull("error")) o.getString("error") else null,
            startedWallMs = o.optLong("startedWallMs", 0L),
        )
    }.getOrNull()
}

/**
 * Resolves the shared [TripClock] for a trip across both live preview and
 * Media3 export. Falls back to the journal's monotonic start if video zero
 * was not observed.
 */
fun resolveTripClock(manifest: TripManifest, journal: Journal?, hudDelayMs: Long): TripClock {
    val zeroNs = manifest.anchors.videoZeroMonoNs ?: journal?.header?.monoStartNs ?: 0L
    return TripClock(videoZeroMonoNs = zeroNs, hudDelayMs = hudDelayMs)
}

/**
 * Computes the tuple of raw readings visible on [layout] at [journalTimeUs].
 *
 * When consecutive video frames yield equal lists, the rendered HUD bitmap is
 * pixel-identical, allowing Media3's `BitmapOverlay` to reuse the existing GL
 * texture without redrawing the Canvas or re-uploading pixels.
 */
internal fun visibleReadingSignature(
    catalog: SignalCatalog?,
    layout: HudLayout,
    timeline: TripTimeline?,
    journalTimeUs: Long,
): List<Long?> {
    return layout.orderedWidgets().map { widget ->
        val signal = PhoneGpsSignals.resolveSignal(catalog, widget.signalId)
        val lostBit = if (layout.showLostFrameWarning && signal != null &&
            timeline?.isHeldAcrossLossAt(signal, journalTimeUs) == true
        ) {
            1L
        } else {
            0L
        }
        when {
            signal == null || widget.opacity <= 0f -> null
            widget.presentation == Presentation.EPHEMERAL -> {
                val permille = timeline?.let {
                    val alpha = it.ephemeralAlphaAt(signal, journalTimeUs, invert = widget.invertBoolean)
                    (alpha * EPHEMERAL_SIGNATURE_SCALE).roundToLong()
                } ?: 0L
                (permille shl 1) or lostBit
            }
            widget.presentation == Presentation.MINIMAP ->
                timeline?.gpsTrack?.poseSignatureAt(journalTimeUs)?.let { sig -> (sig shl 1) or lostBit }
            else -> timeline?.rawAt(signal, journalTimeUs)?.let { raw -> (raw shl 1) or lostBit }
        }
    }
}

private const val EPHEMERAL_SIGNATURE_SCALE = 1_000f
