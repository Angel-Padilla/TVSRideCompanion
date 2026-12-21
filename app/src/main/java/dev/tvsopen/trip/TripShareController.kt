package dev.tvsopen.trip

import android.content.Context
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Orchestrates rendering and direct social-media sharing (`Intent.ACTION_SEND`)
 * for static summary cards (`PNG` / `JPEG`), animated summary reels (`MP4`),
 * and HUD-rendered or original ride videos (`MP4`).
 */
@Suppress("TooManyFunctions") // cohesive social-media share preparation controller for cards, reels, and HUD clips
class TripShareController(
    context: Context,
    val tripId: String,
) : Closeable {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var shareJob: Job? = null

    data class State(
        val includeCaption: Boolean = true,
        val alsoSaveToGallery: Boolean = false,
        val progress: SummaryExportProgress? = null,
        val readyToShare: PreparedTripShare? = null,
    ) {
        val isPreparing: Boolean get() = progress?.isRunning == true
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun setIncludeCaption(include: Boolean) {
        _state.update { it.copy(includeCaption = include) }
    }

    fun setAlsoSaveToGallery(save: Boolean) {
        _state.update { it.copy(alsoSaveToGallery = save) }
    }

    fun consumeReadyShare() {
        _state.update { it.copy(readyToShare = null) }
    }

    fun cancelShare() {
        shareJob?.cancel()
    }

    /** Render a static `PNG` or `JPEG` summary card into `cacheDir/export/` and open the share chooser. */
    // Rendering and file IO errors all surface cleanly in State.progress.
    @Suppress("TooGenericExceptionCaught")
    fun shareSummaryCard(
        format: SummaryImageFormat,
        captureTimeUs: Long,
        reviewState: TripReviewController.State,
        summaryState: TripSummaryController.State,
    ) {
        val request = buildSummaryRequest(reviewState, summaryState) ?: return
        if (_state.value.isPreparing) return
        val aspect = summaryState.exportOptions.aspect
        val saveCopy = _state.value.alsoSaveToGallery
        val caption = resolveCaption(summaryState.activeAnalytics)
        _state.update {
            it.copy(
                progress = SummaryExportProgress(
                    status = ExportStatus.RUNNING,
                    percent = HALF_PROGRESS,
                    label = "Preparing ${format.label} card for sharing…",
                ),
            )
        }
        shareJob = scope.launch {
            try {
                val dest = TripShareHelper.allocateShareFile(app, tripId, "card.${format.extension}")
                TripSummaryExporter.renderStaticCardToFile(app, request, format, aspect, captureTimeUs, dest)
                if (saveCopy) {
                    val name = TripSummaryExporter.suggestedImageName(tripId, format)
                    TripSummaryExporter.saveExistingImageToGalleryIfSupported(app, dest, name, format)
                }
                publishReadyShare(
                    file = dest,
                    mimeType = format.mimeType,
                    caption = caption,
                    chooserTitle = "Share trip summary card",
                    doneLabel = "${format.label} summary card ready to share",
                )
            } catch (err: Exception) {
                reportFailure("Card share failed", err.message)
            }
        }
    }

    /** Render an animated `MP4` summary reel (`15s`/`30s`/`60s` or `1×`) and open the share chooser. */
    @Suppress("TooGenericExceptionCaught")
    fun shareSummaryVideo(
        reviewState: TripReviewController.State,
        summaryState: TripSummaryController.State,
    ) {
        val request = buildSummaryRequest(reviewState, summaryState) ?: return
        if (_state.value.isPreparing) return
        val options = summaryState.exportOptions
        val saveCopy = _state.value.alsoSaveToGallery
        val analyticsForCaption = if (options.videoScope == SummaryVideoScope.SELECTED_RANGE) {
            summaryState.rangeAnalytics ?: summaryState.activeAnalytics
        } else {
            summaryState.fullAnalytics ?: summaryState.activeAnalytics
        }
        val caption = resolveCaption(analyticsForCaption)
        val baseLabel = "Preparing ${options.videoPacing.label} MP4"
        setRunningProgress(0, "$baseLabel…")

        shareJob = scope.launch {
            try {
                val dest = TripShareHelper.allocateShareFile(app, tripId, "summary-${options.videoPacing.id}.mp4")
                TripSummaryExporter.renderAnimatedVideoToFile(app, request, options, dest) { pct ->
                    setRunningProgress(pct, "$baseLabel… $pct%")
                }
                if (saveCopy) {
                    val name = TripSummaryExporter.suggestedVideoName(tripId, options.videoPacing)
                    TripSummaryExporter.saveExistingVideoToGalleryIfSupported(app, dest, name)
                }
                publishReadyShare(
                    file = dest,
                    mimeType = VIDEO_MP4_MIME,
                    caption = caption,
                    chooserTitle = "Share trip summary video",
                    doneLabel = "${options.videoPacing.label} MP4 ready to share",
                )
            } catch (_: CancellationException) {
                reportCancelled()
            } catch (err: Exception) {
                reportFailure("Summary video share failed", err.message)
            }
        }
    }

    /** Prepare the camera recording (`WITH_HUD` or `ORIGINAL`) and open the share chooser. */
    @Suppress("TooGenericExceptionCaught")
    fun shareRideRecording(
        mode: ExportMode,
        reviewState: TripReviewController.State,
        summaryState: TripSummaryController.State,
    ) {
        val files = reviewState.files
        val manifest = reviewState.manifest
        val canShareVideo = reviewState.hasVideo && !_state.value.isPreparing
        if (files == null || manifest == null || !canShareVideo) return
        val saveCopy = _state.value.alsoSaveToGallery
        val caption = resolveCaption(summaryState.fullAnalytics)
        val modeTag = if (mode == ExportMode.WITH_HUD) "HUD video" else "original video"
        setRunningProgress(0, "Preparing $modeTag…")

        val exportReq = TripExportRequest(
            files = files,
            manifest = manifest,
            catalog = reviewState.catalog,
            journal = reviewState.journal,
            timeline = reviewState.timeline,
            layoutSnapshot = reviewState.layout,
        )
        shareJob = scope.launch {
            try {
                val suffix = if (mode == ExportMode.WITH_HUD) "hud.mp4" else "original.mp4"
                val dest = TripShareHelper.allocateShareFile(app, tripId, suffix)
                TripExporter.renderToShareFile(app, exportReq, mode, dest) { pct ->
                    setRunningProgress(pct, "Preparing $modeTag… $pct%")
                }
                if (saveCopy) {
                    val name = TripExporter.suggestedFileName(tripId, mode)
                    TripSummaryExporter.saveExistingVideoToGalleryIfSupported(app, dest, name)
                }
                publishReadyShare(
                    file = dest,
                    mimeType = VIDEO_MP4_MIME,
                    caption = caption,
                    chooserTitle = "Share ride video",
                    doneLabel = "Ride video ready to share",
                )
            } catch (_: CancellationException) {
                reportCancelled()
            } catch (err: Exception) {
                reportFailure("Video share failed", err.message)
            }
        }
    }

    override fun close() {
        shareJob?.cancel()
        scope.cancel()
    }

    private fun resolveCaption(analytics: TripAnalytics?): String? =
        if (_state.value.includeCaption) TripShareHelper.formatRideCaption(analytics) else null

    private fun buildSummaryRequest(
        reviewState: TripReviewController.State,
        summaryState: TripSummaryController.State,
    ): SummaryExportRequest? {
        val files = reviewState.files
        val manifest = reviewState.manifest
        return if (files == null || manifest == null) {
            null
        } else {
            SummaryExportRequest(
                files = files,
                manifest = manifest,
                timeline = reviewState.timeline,
                config = summaryState.config,
                fullAnalytics = summaryState.fullAnalytics,
                rangeAnalytics = summaryState.rangeAnalytics,
                totalDurationUs = maxOf(reviewState.durationUs, summaryState.totalDurationUs),
                rangeStartUs = summaryState.rangeStartUs,
                rangeEndUs = summaryState.rangeEndUs,
                filterStatsToRange = summaryState.filterStatsToRange,
            )
        }
    }

    private fun setRunningProgress(pct: Int, label: String) {
        _state.update {
            it.copy(
                progress = SummaryExportProgress(
                    status = ExportStatus.RUNNING,
                    percent = pct,
                    label = label,
                ),
            )
        }
    }

    private fun publishReadyShare(
        file: java.io.File,
        mimeType: String,
        caption: String?,
        chooserTitle: String,
        doneLabel: String,
    ) {
        _state.update {
            it.copy(
                progress = SummaryExportProgress(
                    status = ExportStatus.SUCCEEDED,
                    percent = FULL_PROGRESS,
                    label = doneLabel,
                ),
                readyToShare = PreparedTripShare(
                    file = file,
                    mimeType = mimeType,
                    caption = caption,
                    chooserTitle = chooserTitle,
                ),
            )
        }
    }

    private fun reportCancelled() {
        _state.update {
            it.copy(
                progress = SummaryExportProgress(
                    status = ExportStatus.CANCELLED,
                    label = "Share preparation cancelled",
                ),
            )
        }
    }

    private fun reportFailure(prefix: String, detail: String?) {
        _state.update {
            it.copy(
                progress = SummaryExportProgress(
                    status = ExportStatus.FAILED,
                    label = prefix,
                    error = detail ?: prefix,
                ),
            )
        }
    }

    private companion object {
        const val VIDEO_MP4_MIME = "video/mp4"
        const val HALF_PROGRESS = 50
        const val FULL_PROGRESS = 100
    }
}
