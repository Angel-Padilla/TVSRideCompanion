package dev.tvsopen.trip

import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/** Where a trip's capture stands. Persisted, so a crash leaves an honest record. */
enum class CaptureState {
    PREPARING,
    RECORDING,
    FINALIZING,
    READY,

    /** The app or camera stopped before CameraX finalized the clip. */
    INTERRUPTED,
    FAILED,
    ;

    /** States only a live capture can be in; anything else is settled. */
    val inProgress: Boolean get() = this == PREPARING || this == RECORDING || this == FINALIZING
}

/** Whether a trip was started as a continuous video recording or a telemetry-only trip log. */
enum class TripCaptureMode(val id: String, val label: String) {
    RECORD_VIDEO("record_video", "Record trip"),
    LOG_ONLY("log_only", "Log trip"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): TripCaptureMode {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: RECORD_VIDEO
        }
    }
}

/** The saved clip's geometry, read from the file after finalization. */
data class VideoInfo(
    val width: Int,
    val height: Int,
    /** Display rotation stored in the container, degrees clockwise. */
    val rotationDegrees: Int,
    val durationUs: Long,
    val hasAudio: Boolean,
    /** Presentation time of the first video sample; the clip's zero. */
    val firstVideoSampleUs: Long,
)

/**
 * Monotonic-clock evidence for aligning video with telemetry, all from
 * `SystemClock.elapsedRealtimeNanos()`. The capture spike reads these to
 * measure startup offset and drift; [videoZeroMonoNs] is what playback uses.
 */
data class SyncAnchors(
    /** When the rider's Record tap asked CameraX to start. */
    val recordRequestMonoNs: Long? = null,
    /** Receipt of CameraX `VideoRecordEvent.Start`. */
    val startEventMonoNs: Long? = null,
    /** Receipt of CameraX `VideoRecordEvent.Finalize`. */
    val finalizeEventMonoNs: Long? = null,
    /** Status events kept by [StatusSampler]: early ones for the estimate, later ones for drift. */
    val status: List<VideoZeroEstimate.Observation> = emptyList(),
    /** First video frame on the monotonic clock: [VideoZeroEstimate] for now. */
    val videoZeroMonoNs: Long? = null,
)

/** `trip.json`: everything about a trip except the clip, telemetry and layout. */
data class TripManifest(
    val id: String,
    /** [dev.tvsopen.protocol.VehicleModel.id] at capture time. */
    val vehicle: String,
    /** Signal catalog the telemetry was recorded for; null when the model has none. */
    val catalogId: String?,
    val catalogRevision: Int?,
    val createdWallMs: Long,
    val state: CaptureState,
    val audioRequested: Boolean,
    val mode: TripCaptureMode = TripCaptureMode.RECORD_VIDEO,
    /** Total logged duration in microseconds for [TripCaptureMode.LOG_ONLY] trips without `original.mp4`. */
    val durationUs: Long? = null,
    val requestedQuality: String? = null,
    val requestedFps: Int? = null,
    val anchors: SyncAnchors = SyncAnchors(),
    val video: VideoInfo? = null,
    /** Matching [dev.tvsopen.session.Ride.startedAt] when a connected ride overlapped capture. */
    val rideSummaryId: String? = null,
    /** Accepted telemetry frames written to `telemetry.jsonl`; null for older manifests. */
    val telemetryFrames: Int? = null,
    /** Diagnostic note persisted when telemetry is empty or missing core HUD frame families. */
    val telemetryDiagnostic: String? = null,
    /** What went wrong, for FAILED or INTERRUPTED. */
    val error: String? = null,
    val schema: Int = SCHEMA,
) {
    companion object {
        const val SCHEMA = 1
    }
}

internal object TripManifestCodec {
    fun encode(m: TripManifest): String = JSONObject()
        .put("schema", m.schema)
        .put("id", m.id)
        .put("vehicle", m.vehicle)
        .putOpt("catalog", m.catalogId)
        .putOpt("catalogRevision", m.catalogRevision)
        .put("createdWallMs", m.createdWallMs)
        .put("state", m.state.name)
        .put("audioRequested", m.audioRequested)
        .put("mode", m.mode.id)
        .putOpt("durationUs", m.durationUs)
        .putOpt("requestedQuality", m.requestedQuality)
        .putOpt("requestedFps", m.requestedFps)
        .put("anchors", encode(m.anchors))
        .putOpt("video", m.video?.let(::encode))
        .putOpt("rideSummaryId", m.rideSummaryId)
        .putOpt("telemetryFrames", m.telemetryFrames)
        .putOpt("telemetryDiagnostic", m.telemetryDiagnostic)
        .putOpt("error", m.error)
        .toString(2)

    fun decode(text: String): TripManifest? = runCatching {
        val o = JSONObject(text)
        TripManifest(
            id = o.getString("id"),
            vehicle = o.getString("vehicle"),
            catalogId = o.optStringOrNull("catalog"),
            catalogRevision = o.optIntOrNull("catalogRevision"),
            createdWallMs = o.getLong("createdWallMs"),
            state = CaptureState.valueOf(o.getString("state")),
            audioRequested = o.getBoolean("audioRequested"),
            mode = TripCaptureMode.fromIdOrName(o.optStringOrNull("mode")),
            durationUs = o.optLongOrNull("durationUs"),
            requestedQuality = o.optStringOrNull("requestedQuality"),
            requestedFps = o.optIntOrNull("requestedFps"),
            anchors = o.optJSONObject("anchors")?.let(::decodeAnchors) ?: SyncAnchors(),
            video = o.optJSONObject("video")?.let(::decodeVideo),
            rideSummaryId = o.optStringOrNull("rideSummaryId"),
            telemetryFrames = if (o.has("telemetryFrames") && !o.isNull("telemetryFrames")) {
                o.getInt("telemetryFrames")
            } else {
                null
            },
            telemetryDiagnostic = o.optStringOrNull("telemetryDiagnostic"),
            error = o.optStringOrNull("error"),
            schema = o.getInt("schema"),
        )
    }.getOrNull()

    private fun encode(a: SyncAnchors): JSONObject = JSONObject()
        .putOpt("recordRequestMonoNs", a.recordRequestMonoNs)
        .putOpt("startEventMonoNs", a.startEventMonoNs)
        .putOpt("finalizeEventMonoNs", a.finalizeEventMonoNs)
        .putOpt("videoZeroMonoNs", a.videoZeroMonoNs)
        .put(
            "status",
            JSONArray().apply {
                for (s in a.status) put(JSONArray().put(s.callbackMonoNs).put(s.recordedDurationNs))
            },
        )

    private fun decodeAnchors(o: JSONObject): SyncAnchors {
        val status = o.optJSONArray("status") ?: JSONArray()
        return SyncAnchors(
            recordRequestMonoNs = o.optLongOrNull("recordRequestMonoNs"),
            startEventMonoNs = o.optLongOrNull("startEventMonoNs"),
            finalizeEventMonoNs = o.optLongOrNull("finalizeEventMonoNs"),
            videoZeroMonoNs = o.optLongOrNull("videoZeroMonoNs"),
            status = (0 until status.length()).map {
                val pair = status.getJSONArray(it)
                VideoZeroEstimate.Observation(pair.getLong(0), pair.getLong(1))
            },
        )
    }

    private fun encode(v: VideoInfo): JSONObject = JSONObject()
        .put("width", v.width)
        .put("height", v.height)
        .put("rotationDegrees", v.rotationDegrees)
        .put("durationUs", v.durationUs)
        .put("hasAudio", v.hasAudio)
        .put("firstVideoSampleUs", v.firstVideoSampleUs)

    private fun decodeVideo(o: JSONObject) = VideoInfo(
        width = o.getInt("width"),
        height = o.getInt("height"),
        rotationDegrees = o.getInt("rotationDegrees"),
        durationUs = o.getLong("durationUs"),
        hasAudio = o.getBoolean("hasAudio"),
        firstVideoSampleUs = o.getLong("firstVideoSampleUs"),
    )

    private fun JSONObject.optIntOrNull(key: String): Int? = if (has(key) && !isNull(key)) getInt(key) else null

    private fun JSONObject.optLongOrNull(key: String): Long? = if (has(key) && !isNull(key)) getLong(key) else null

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) getString(key) else null
}

/** One trip's private files. The original and telemetry are immutable once READY. */
class TripFiles(val dir: File) {
    val manifest: File get() = File(dir, "trip.json")
    val video: File get() = File(dir, "original.mp4")
    val telemetry: File get() = File(dir, "telemetry.jsonl")
    val hud: File get() = File(dir, "hud.json")
    val summary: File get() = File(dir, "summary.json")
    val mediaDir: File get() = File(dir, "media")
    val exportJob: File get() = File(dir, "export.json")
    val id: String get() = dir.name
}

/** A stored trip as the recordings list shows it. */
data class TripEntry(val files: TripFiles, val manifest: TripManifest, val sizeBytes: Long)

/**
 * App-private trip projects under [root], one directory per trip ID. Plain
 * file IO, no Android types, so it is tested on the JVM; callers run it off
 * the main thread.
 */
class TripStore(private val root: File) {
    fun files(id: String): TripFiles {
        require(ID.matches(id)) { "bad trip id $id" }
        return TripFiles(File(root, id))
    }

    /** True when the partition holding [root] has enough free space to begin recording. */
    fun hasCaptureSpace(
        usableBytes: Long = generateSequence(root) { it.parentFile }.firstOrNull(File::exists)?.usableSpace ?: 0L,
    ): Boolean = usableBytes >= MIN_CAPTURE_FREE_BYTES

    /** Create the directory and first manifest for a new trip. */
    @Throws(IOException::class)
    fun create(manifest: TripManifest): TripFiles {
        val files = files(manifest.id)
        if (!files.dir.mkdirs()) throw IOException("cannot create ${files.dir}")
        save(files, manifest)
        return files
    }

    /** Replace `trip.json` atomically: a crash leaves the old or the new file, never half. */
    @Throws(IOException::class)
    fun save(files: TripFiles, manifest: TripManifest) =
        writeAtomic(files.manifest, TripManifestCodec.encode(manifest))

    fun load(files: TripFiles): TripManifest? =
        files.manifest.takeIf(File::isFile)?.let { runCatching { it.readText() }.getOrNull() }
            ?.let(TripManifestCodec::decode)

    /** Replace `hud.json` atomically. */
    @Throws(IOException::class)
    fun saveHud(files: TripFiles, layout: HudLayout) =
        writeAtomic(files.hud, HudLayoutCodec.encode(layout))

    fun loadHud(files: TripFiles): HudLayout? =
        files.hud.takeIf(File::isFile)?.let { runCatching { it.readText() }.getOrNull() }
            ?.let(HudLayoutCodec::decode)

    /** Every trip with a readable manifest, newest first. */
    fun list(): List<TripEntry> =
        root.listFiles().orEmpty()
            .filter { it.isDirectory && ID.matches(it.name) }
            .mapNotNull { dir ->
                val files = TripFiles(dir)
                load(files)?.let { TripEntry(files, it, sizeOf(dir)) }
            }
            .sortedByDescending { it.manifest.createdWallMs }

    /** Delete a trip's video, telemetry and layout. */
    fun delete(id: String): Boolean = files(id).dir.deleteRecursively()

    /**
     * Mark trips a dead process left mid-capture as INTERRUPTED. Call once
     * before any capture starts. Returns the trips it changed.
     */
    fun recoverInterrupted(): List<TripEntry> = list()
        .filter { it.manifest.state.inProgress }
        .map { entry ->
            val m = entry.manifest.copy(
                state = CaptureState.INTERRUPTED,
                error = entry.manifest.error ?: "Capture ended before the clip was finalized",
            )
            runCatching { save(entry.files, m) }
            entry.copy(manifest = m)
        }

    companion object {
        /** Working space reserved before starting a capture (64 MiB). */
        const val MIN_CAPTURE_FREE_BYTES = 64L * 1024L * 1024L

        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
        private const val SUFFIX_RADIX = 36
        private const val SUFFIX_LENGTH = 4
        private const val SUFFIX_BOUND = 36 * 36 * 36 * 36

        /** A new trip ID: local start time, readable in a file listing, plus a short random suffix. */
        fun newId(wallMs: Long, zone: TimeZone = TimeZone.getDefault(), random: Random = Random.Default): String {
            val format = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).apply { timeZone = zone }
            val suffix = random.nextInt(SUFFIX_BOUND).toString(SUFFIX_RADIX).padStart(SUFFIX_LENGTH, '0')
            return "trip-${format.format(Date(wallMs))}-$suffix"
        }
    }
}

private fun sizeOf(dir: File): Long = dir.walkBottomUp().filter(File::isFile).sumOf(File::length)

@Throws(IOException::class)
internal fun writeAtomic(target: File, content: String) {
    val tmp = File(target.parentFile, "${target.name}.tmp")
    tmp.writeText(content)
    if (!tmp.renameTo(target)) {
        tmp.delete()
        throw IOException("cannot replace $target")
    }
}
