package dev.tvsopen.trip

import android.content.Context
import android.net.Uri
import java.io.Closeable
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Controller for one trip's Jog-Tracker Summary & Approach A Timeline Media stage.
 *
 * Computes full-trip and selected-range [TripAnalytics] (speed, distance, moving
 * duration, fused barometer + GPS elevation, motorcycle engine peaks), persists
 * [TripSummaryConfig] (`summary.json`), and imports gallery photos (with EXIF
 * capture-time matching), synced video clips, or extracted video-frame snapshots.
 */
@Suppress("TooManyFunctions") // cohesive summary analytics, range selection, and Approach A media controller
class TripSummaryController(
    context: Context,
    val tripId: String,
    private val store: TripStore = TripStore(File(context.applicationContext.filesDir, "trips")),
) : Closeable {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val saveMutex = Mutex()
    private var pendingSave: TripSummaryConfig? = null
    private var saveJob: Job? = null
    private var exportJob: Job? = null
    private var activeTimeline: TripTimeline? = null
    private var activeFiles: TripFiles? = null
    private var activeManifest: TripManifest? = null

    data class State(
        val config: TripSummaryConfig = TripSummaryConfig(),
        val fullAnalytics: TripAnalytics? = null,
        val rangeAnalytics: TripAnalytics? = null,
        val rangeStartUs: Long = 0L,
        val rangeEndUs: Long = 0L,
        val filterStatsToRange: Boolean = false,
        val totalDurationUs: Long = 0L,
        val exportOptions: SummaryExportOptions = SummaryExportOptions(),
        val exportProgress: SummaryExportProgress? = null,
        val statusMessage: String? = null,
        val statusIsError: Boolean = false,
    ) {
        val activeAnalytics: TripAnalytics?
            get() = if (filterStatsToRange) rangeAnalytics ?: fullAnalytics else fullAnalytics
        val isExporting: Boolean
            get() = exportProgress?.isRunning == true
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Bind or refresh from the loaded [TripReviewController.State] once disk loading completes. */
    fun bindLoadedTrip(
        files: TripFiles?,
        manifest: TripManifest?,
        timeline: TripTimeline?,
        durationUs: Long,
    ) {
        if (files == null || manifest == null) return
        val sameBinding = activeFiles?.dir == files.dir && activeTimeline === timeline &&
            _state.value.totalDurationUs == durationUs
        if (sameBinding && _state.value.fullAnalytics != null) return

        activeFiles = files
        activeManifest = manifest
        activeTimeline = timeline

        scope.launch {
            val loadedConfig = withContext(Dispatchers.IO) { store.loadSummary(files) }
            val safeDur = maxOf(durationUs, timeline?.endUs ?: 0L, 0L)
            val defaultStart = (safeDur * DEFAULT_RANGE_START_RATIO).toLong()
            val defaultEnd = (safeDur * DEFAULT_RANGE_END_RATIO).toLong().coerceAtLeast(defaultStart)
            val full = timeline?.let {
                withContext(Dispatchers.Default) { TripSummaryEngine.analyze(it, fullDurationUs = safeDur) }
            }
            val sub = timeline?.let {
                withContext(Dispatchers.Default) {
                    TripSummaryEngine.analyze(
                        timeline = it,
                        fullDurationUs = safeDur,
                        rangeStartUs = defaultStart,
                        rangeEndUs = defaultEnd,
                    )
                }
            }
                    val defaultAspect = if (manifest.video != null && !manifest.video.isPortrait) {
                        SummaryExportAspect.LANDSCAPE
                    } else {
                        SummaryExportAspect.PORTRAIT
                    }
                    _state.update {
                        it.copy(
                            config = loadedConfig,
                            fullAnalytics = full,
                            rangeAnalytics = sub,
                            rangeStartUs = defaultStart,
                            rangeEndUs = defaultEnd,
                            totalDurationUs = safeDur,
                            exportOptions = it.exportOptions.copy(aspect = defaultAspect),
                        )
                    }
        }
    }

    fun setStageBackground(bg: SummaryStageBackground) {
        mutateConfig { it.copy(stageBackground = bg) }
    }

    fun swapStageAndInset() {
        mutateConfig {
            val nextBg = if (it.stageBackground == SummaryStageBackground.MEDIA) {
                SummaryStageBackground.GPS_TRACK
            } else {
                SummaryStageBackground.MEDIA
            }
            it.copy(stageBackground = nextBg)
        }
    }

    fun setGpsMapStyle(style: MiniMapStyle) {
        mutateConfig { it.copy(gpsMapStyle = style) }
    }

    fun setGpsCameraMode(mode: MiniMapCameraMode) {
        mutateConfig {
            val nextPerspective = if (mode == MiniMapCameraMode.FOLLOW_HEADING_UP) {
                it.gpsPerspective
            } else {
                MiniMapPerspective.TOP_DOWN
            }
            it.copy(gpsCameraMode = mode, gpsPerspective = nextPerspective)
        }
    }

    fun updateGpsMapConfig(transform: (TripSummaryConfig) -> TripSummaryConfig) {
        mutateConfig { transform(it).sanitizedGps() }
    }

    fun setShowInsetElement(show: Boolean) {
        mutateConfig { it.copy(showInsetElement = show) }
    }

    fun updateInsetPosition(normX: Float, normY: Float) {
        mutateConfig { it.withInsetPosition(normX, normY) }
    }

    fun setInsetScale(scale: Float) {
        mutateConfig { it.withInsetScale(scale) }
    }

    fun setGradingOpacity(opacity: Float) {
        mutateConfig { it.withGradingOpacity(opacity) }
    }

    fun setFilterStatsToRange(enabled: Boolean) {
        _state.update { it.copy(filterStatsToRange = enabled) }
    }

    fun setSelectedRange(startUs: Long, endUs: Long) {
        val total = _state.value.totalDurationUs.coerceAtLeast(0L)
        val clampedStart = startUs.coerceIn(0L, total)
        val clampedEnd = endUs.coerceIn(clampedStart, total)
        _state.update { it.copy(rangeStartUs = clampedStart, rangeEndUs = clampedEnd) }
        val tl = activeTimeline ?: return
        scope.launch {
            val sub = withContext(Dispatchers.Default) {
                TripSummaryEngine.analyze(
                    timeline = tl,
                    fullDurationUs = total,
                    rangeStartUs = clampedStart,
                    rangeEndUs = clampedEnd,
                )
            }
            _state.update { s ->
                if (s.rangeStartUs == clampedStart && s.rangeEndUs == clampedEnd) {
                    s.copy(rangeAnalytics = sub)
                } else {
                    s
                }
            }
        }
    }

    fun importWholeTripPhoto(uri: Uri) {
        val files = activeFiles ?: return
        val wallStart = activeManifest?.createdWallMs ?: 0L
        val durUs = _state.value.totalDurationUs
        _state.update { it.copy(statusMessage = "Importing background photo…", statusIsError = false) }
        scope.launch {
            TripSummaryMediaStore.importPhoto(app, files, uri, wallStart, durUs).fold(
                onSuccess = { asset ->
                    mutateConfig {
                        it.copy(
                            wholeTripPhotoPath = asset.relativePath,
                            wholeTripPhotoLabel = asset.displayName,
                        )
                    }
                    _state.update { it.copy(statusMessage = "Set whole-trip background photo", statusIsError = false) }
                },
                onFailure = { err -> reportError("Photo import failed: ${err.message}") },
            )
        }
    }

    fun clearWholeTripPhoto() {
        mutateConfig { it.copy(wholeTripPhotoPath = null) }
    }

    fun pinPhotoFromUri(uri: Uri, fallbackAtUs: Long) {
        val files = activeFiles ?: return
        val wallStart = activeManifest?.createdWallMs ?: 0L
        val durUs = _state.value.totalDurationUs
        _state.update { it.copy(statusMessage = "Importing timeline snapshot…", statusIsError = false) }
        scope.launch {
            TripSummaryMediaStore.importPhoto(app, files, uri, wallStart, durUs).fold(
                onSuccess = { asset ->
                    val pinnedUs = asset.exifTripOffsetUs ?: fallbackAtUs.coerceIn(0L, durUs.coerceAtLeast(0L))
                    val tag = if (asset.exifTripOffsetUs != null) "EXIF photo" else "Pinned photo"
                    val item = SummaryMediaItem(
                        id = SummaryMediaItem.newId(),
                        kind = SummaryMediaKind.PHOTO,
                        placement = SummaryPlacementKind.POINT,
                        relativePath = asset.relativePath,
                        label = "$tag @ ${formatTimeLabel(pinnedUs)}",
                        atUs = pinnedUs,
                    )
                    mutateConfig { it.addItem(item) }
                    _state.update { it.copy(statusMessage = "${item.label} added", statusIsError = false) }
                },
                onFailure = { err -> reportError("Photo pin failed: ${err.message}") },
            )
        }
    }

    fun assignPhotoRangeFromUri(uri: Uri, startUs: Long, endUs: Long) {
        val files = activeFiles ?: return
        val wallStart = activeManifest?.createdWallMs ?: 0L
        val durUs = _state.value.totalDurationUs
        val (sUs, eUs) = normalizedRange(startUs, endUs, durUs)
        _state.update { it.copy(statusMessage = "Importing range photo…", statusIsError = false) }
        scope.launch {
            TripSummaryMediaStore.importPhoto(app, files, uri, wallStart, durUs).fold(
                onSuccess = { asset ->
                    val item = SummaryMediaItem(
                        id = SummaryMediaItem.newId(),
                        kind = SummaryMediaKind.PHOTO,
                        placement = SummaryPlacementKind.RANGE,
                        relativePath = asset.relativePath,
                        label = "Photo @ ${formatTimeLabel(sUs)}–${formatTimeLabel(eUs)}",
                        startUs = sUs,
                        endUs = eUs,
                    )
                    mutateConfig { it.addItem(item) }
                    _state.update { it.copy(statusMessage = "${item.label} added", statusIsError = false) }
                },
                onFailure = { err -> reportError("Range photo failed: ${err.message}") },
            )
        }
    }

    fun assignVideoRangeFromUri(uri: Uri, startUs: Long, endUs: Long) {
        val files = activeFiles ?: return
        val durUs = _state.value.totalDurationUs
        val (sUs, eUs) = normalizedRange(startUs, endUs, durUs)
        _state.update { it.copy(statusMessage = "Importing video clip…", statusIsError = false) }
        scope.launch {
            TripSummaryMediaStore.importVideoClip(app, files, uri).fold(
                onSuccess = { asset ->
                    val effectiveEnd = asset.videoDurationUs?.let { clipDur ->
                        minOf(durUs.coerceAtLeast(sUs), maxOf(eUs, sUs + minOf(clipDur, eUs - sUs)))
                    } ?: eUs
                    val item = SummaryMediaItem(
                        id = SummaryMediaItem.newId(),
                        kind = SummaryMediaKind.VIDEO,
                        placement = SummaryPlacementKind.RANGE,
                        relativePath = asset.relativePath,
                        label = "Video @ ${formatTimeLabel(sUs)}–${formatTimeLabel(effectiveEnd)}",
                        startUs = sUs,
                        endUs = effectiveEnd,
                    )
                    mutateConfig { it.addItem(item) }
                    _state.update { it.copy(statusMessage = "${item.label} synced", statusIsError = false) }
                },
                onFailure = { err -> reportError("Video clip import failed: ${err.message}") },
            )
        }
    }

    /** Grab a JPEG snapshot from `original.mp4` at [videoTimeUs] and attach as whole-trip, point pin, or range. */
    fun grabTripVideoFrame(videoTimeUs: Long, asWholeTrip: Boolean = false, asRange: Boolean = false) {
        val files = activeFiles ?: return
        _state.update { it.copy(statusMessage = "Extracting video frame…", statusIsError = false) }
        scope.launch {
            TripSummaryMediaStore.grabVideoFrame(files, files.video, videoTimeUs).fold(
                onSuccess = { asset ->
                    when {
                        asWholeTrip -> mutateConfig {
                            it.copy(
                                wholeTripPhotoPath = asset.relativePath,
                                wholeTripPhotoLabel = "Frame @ ${formatTimeLabel(videoTimeUs)}",
                            )
                        }
                        asRange -> {
                            val (sUs, eUs) = normalizedRange(
                                _state.value.rangeStartUs,
                                _state.value.rangeEndUs,
                                _state.value.totalDurationUs,
                            )
                            val item = SummaryMediaItem(
                                id = SummaryMediaItem.newId(),
                                kind = SummaryMediaKind.PHOTO,
                                placement = SummaryPlacementKind.RANGE,
                                relativePath = asset.relativePath,
                                label = "Frame @ ${formatTimeLabel(sUs)}–${formatTimeLabel(eUs)}",
                                startUs = sUs,
                                endUs = eUs,
                            )
                            mutateConfig { it.addItem(item) }
                        }
                        else -> {
                            val item = SummaryMediaItem(
                                id = SummaryMediaItem.newId(),
                                kind = SummaryMediaKind.PHOTO,
                                placement = SummaryPlacementKind.POINT,
                                relativePath = asset.relativePath,
                                label = "Frame @ ${formatTimeLabel(videoTimeUs)}",
                                atUs = videoTimeUs.coerceAtLeast(0L),
                            )
                            mutateConfig { it.addItem(item) }
                        }
                    }
                    _state.update { it.copy(statusMessage = "Captured video frame snapshot", statusIsError = false) }
                },
                onFailure = { err -> reportError("Frame capture failed: ${err.message}") },
            )
        }
    }

    /** Place the trip's recorded `original.mp4` onto `[startUs, endUs]` synced to its matching timestamp. */
    fun syncMainRecordingToRange(startUs: Long, endUs: Long) {
        val files = activeFiles ?: return
        if (!files.video.isFile) return
        val (sUs, eUs) = normalizedRange(startUs, endUs, _state.value.totalDurationUs)
        val item = SummaryMediaItem(
            id = SummaryMediaItem.newId(),
            kind = SummaryMediaKind.VIDEO,
            placement = SummaryPlacementKind.RANGE,
            relativePath = files.video.name,
            label = "Trip video @ ${formatTimeLabel(sUs)}–${formatTimeLabel(eUs)}",
            startUs = sUs,
            endUs = eUs,
            videoTrimStartUs = sUs,
        )
        mutateConfig { it.addItem(item) }
        _state.update { it.copy(statusMessage = "${item.label} synced", statusIsError = false) }
    }

    fun removeMediaItem(id: String) {
        mutateConfig { it.removeItem(id) }
    }

    fun updateExportOptions(transform: (SummaryExportOptions) -> SummaryExportOptions) {
        _state.update { it.copy(exportOptions = transform(it.exportOptions)) }
    }

    fun exportStaticCard(format: SummaryImageFormat, captureTimeUs: Long, targetDocumentUri: Uri? = null) {
        val req = buildExportRequest() ?: return
        if (_state.value.isExporting) return
        val aspect = _state.value.exportOptions.aspect
        _state.update {
            it.copy(
                exportProgress = SummaryExportProgress(
                    status = ExportStatus.RUNNING,
                    percent = HALF_PROGRESS,
                    label = "Saving ${format.label} summary card…",
                ),
            )
        }
        exportJob = scope.launch {
            TripSummaryExporter.exportStaticCard(app, req, format, aspect, captureTimeUs, targetDocumentUri).fold(
                onSuccess = { uri ->
                    _state.update {
                        it.copy(
                            exportProgress = SummaryExportProgress(
                                status = ExportStatus.SUCCEEDED,
                                percent = FULL_PROGRESS,
                                label = "Saved ${format.label} summary card to Pictures/TVSRide",
                                outputUri = uri.toString(),
                            ),
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            exportProgress = SummaryExportProgress(
                                status = ExportStatus.FAILED,
                                label = "${format.label} card export failed",
                                error = err.message ?: "Could not save summary card",
                            ),
                        )
                    }
                },
            )
        }
    }

    // Media3 Transformer, MediaStore, and file errors all surface cleanly in SummaryExportProgress.
    @Suppress("TooGenericExceptionCaught")
    fun exportAnimatedVideo(targetDocumentUri: Uri? = null) {
        val req = buildExportRequest() ?: return
        if (_state.value.isExporting) return
        val options = _state.value.exportOptions
        val runLabel = "Rendering ${options.videoPacing.label} MP4"
        _state.update {
            it.copy(
                exportProgress = SummaryExportProgress(
                    status = ExportStatus.RUNNING,
                    percent = 0,
                    label = "$runLabel…",
                ),
            )
        }
        exportJob = scope.launch {
            try {
                val uri = TripSummaryExporter.exportAnimatedVideo(app, req, options, targetDocumentUri) { pct ->
                    _state.update { s ->
                        s.copy(
                            exportProgress = SummaryExportProgress(
                                status = ExportStatus.RUNNING,
                                percent = pct,
                                label = "$runLabel… $pct%",
                            ),
                        )
                    }
                }
                _state.update {
                    it.copy(
                        exportProgress = SummaryExportProgress(
                            status = ExportStatus.SUCCEEDED,
                            percent = FULL_PROGRESS,
                            label = "Saved ${options.videoPacing.label} MP4 to Movies/TVSRide",
                            outputUri = uri.toString(),
                        ),
                    )
                }
            } catch (_: CancellationException) {
                _state.update {
                    it.copy(
                        exportProgress = SummaryExportProgress(
                            status = ExportStatus.CANCELLED,
                            label = "Summary video export cancelled",
                        ),
                    )
                }
            } catch (err: Exception) {
                _state.update {
                    it.copy(
                        exportProgress = SummaryExportProgress(
                            status = ExportStatus.FAILED,
                            label = "Summary video export failed",
                            error = err.message ?: "Could not encode summary video",
                        ),
                    )
                }
            }
        }
    }

    fun cancelSummaryExport() {
        exportJob?.cancel()
    }

    private fun buildExportRequest(): SummaryExportRequest? {
        val files = activeFiles
        val manifest = activeManifest
        if (files == null || manifest == null) return null
        val s = _state.value
        return SummaryExportRequest(
            files = files,
            manifest = manifest,
            timeline = activeTimeline,
            config = s.config,
            fullAnalytics = s.fullAnalytics,
            rangeAnalytics = s.rangeAnalytics,
            totalDurationUs = s.totalDurationUs,
            rangeStartUs = s.rangeStartUs,
            rangeEndUs = s.rangeEndUs,
            filterStatsToRange = s.filterStatsToRange,
        )
    }

    override fun close() {
        exportJob?.cancel()
        val unsaved = pendingSave
        val files = activeFiles
        if (unsaved != null && files != null) {
            pendingSave = null
            runCatching { store.saveSummary(files, unsaved) }
        }
        scope.cancel()
    }

    private fun reportError(msg: String) {
        _state.update { it.copy(statusMessage = msg, statusIsError = true) }
    }

    private fun mutateConfig(transform: (TripSummaryConfig) -> TripSummaryConfig) {
        var next: TripSummaryConfig? = null
        _state.update { current ->
            val updated = transform(current.config)
            next = updated
            current.copy(config = updated)
        }
        val files = activeFiles
        val toSave = next
        if (files == null || toSave == null) return
        pendingSave = toSave
        if (saveJob?.isActive != true) {
            saveJob = scope.launch(Dispatchers.IO) {
                withContext(NonCancellable) {
                    saveMutex.withLock {
                        while (true) {
                            val snap = pendingSave ?: break
                            pendingSave = null
                            runCatching { store.saveSummary(files, snap) }
                        }
                    }
                }
            }
        }
    }

    private fun normalizedRange(startUs: Long, endUs: Long, totalUs: Long): Pair<Long, Long> {
        val cap = totalUs.coerceAtLeast(MIN_RANGE_SPAN_US)
        val s = startUs.coerceIn(0L, cap)
        val e = endUs.coerceIn((s + MIN_RANGE_SPAN_US).coerceAtMost(cap), cap)
        return s to e
    }

    private companion object {
        const val DEFAULT_RANGE_START_RATIO = 0.25
        const val DEFAULT_RANGE_END_RATIO = 0.75
        const val MIN_RANGE_SPAN_US = 1_000_000L
        const val MICROS_PER_SECOND = 1_000_000L
        const val SECONDS_PER_MINUTE = 60L
        const val HALF_PROGRESS = 50
        const val FULL_PROGRESS = 100

        fun formatTimeLabel(us: Long): String {
            val sec = (us.coerceAtLeast(0L)) / MICROS_PER_SECOND
            return String.format(Locale.ROOT, "%02d:%02d", sec / SECONDS_PER_MINUTE, sec % SECONDS_PER_MINUTE)
        }
    }
}
