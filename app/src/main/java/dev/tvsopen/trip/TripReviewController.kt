package dev.tvsopen.trip

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalCatalogs
import dev.tvsopen.protocol.SignalDef
import dev.tvsopen.protocol.VehicleModel
import java.io.Closeable
import java.io.File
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
 * Owns playback, HUD layout persistence, presets, sync adjustment, and export
 * for one saved trip project while Review is open. Keeps media and file work
 * out of Composables.
 */
@Suppress("TooManyFunctions") // cohesive review controller for one trip session
class TripReviewController(
    context: Context,
    val tripId: String,
    private val store: TripStore = TripStore(File(context.applicationContext.filesDir, "trips")),
    private val presetStore: HudPresetStore = HudPresetStore(File(context.applicationContext.filesDir, "trips")),
    private val designPackStore: HudDesignPackStore = HudDesignPackStore.shared(context),
) : Closeable {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val saveMutex = Mutex()
    private var pendingSaveLayout: HudLayout? = null
    private var saveJob: Job? = null
    private var exportJob: Job? = null
    private var player: ExoPlayer? = null
    private var virtualPlayStartMonoNs: Long? = null
    private var virtualPlayStartPosUs: Long = 0L

    data class State(
        val loading: Boolean = true,
        val error: String? = null,
        val files: TripFiles? = null,
        val manifest: TripManifest? = null,
        val catalog: SignalCatalog? = null,
        val journal: Journal? = null,
        val timeline: TripTimeline? = null,
        val layout: HudLayout = HudLayout(),
        val presets: List<HudPreset> = emptyList(),
        val designPacks: List<HudDesignPackSummary> = emptyList(),
        val packGeneration: Int = 0,
        val packMessage: String? = null,
        val packError: Boolean = false,
        val selectedWidgetId: String? = null,
        val isPlaying: Boolean = false,
        val positionUs: Long = 0L,
        val durationUs: Long = 0L,
        val orientedWidth: Int = DEFAULT_VIDEO_W,
        val orientedHeight: Int = DEFAULT_VIDEO_H,
        val export: ExportJobSnapshot? = null,
        val dataframeMessage: String? = null,
        val dataframeError: Boolean = false,
    ) {
        val hasVideo: Boolean get() = !loading && manifest?.video != null && error == null
        val playable: Boolean
            get() = !loading && error == null &&
                (manifest?.video != null || manifest?.mode == TripCaptureMode.LOG_ONLY || timeline != null)
        val isPortrait: Boolean get() = orientedHeight > orientedWidth
        val selectedWidget: HudWidget? get() = selectedWidgetId?.let(layout::widget)
        val exporting: Boolean get() = export?.status == ExportStatus.RUNNING

        /** Journal timestamp corresponding to the current [positionUs] and [HudLayout.hudDelayMs]. */
        val currentJournalUs: Long
            get() {
                val m = manifest ?: return positionUs
                val clock = resolveTripClock(m, journal, layout.hudDelayMs)
                return clock.journalUs(positionUs, journal?.header?.monoStartNs ?: 0L)
            }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        scope.launch { loadTrip() }
    }

    fun attachTextureView(view: TextureView) {
        player?.setVideoTextureView(view)
    }

    fun detachTextureView(view: TextureView) {
        player?.clearVideoTextureView(view)
    }

    fun togglePlay() {
        val p = player
        if (p != null) {
            if (p.isPlaying) {
                p.pause()
            } else {
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
                p.play()
            }
        } else {
            val s = _state.value
            if (s.isPlaying) {
                pause()
            } else {
                val dur = s.durationUs.coerceAtLeast(0L)
                val startFrom = if (dur > 0L && s.positionUs >= dur) 0L else s.positionUs
                virtualPlayStartPosUs = startFrom
                virtualPlayStartMonoNs = SystemClock.elapsedRealtimeNanos()
                _state.update { it.copy(positionUs = startFrom, isPlaying = true) }
            }
        }
    }

    fun pause() {
        val p = player
        if (p != null) {
            p.pause()
        } else if (virtualPlayStartMonoNs != null || _state.value.isPlaying) {
            syncVirtualClock()
            virtualPlayStartMonoNs = null
            _state.update { it.copy(isPlaying = false) }
        }
    }

    fun seekToUs(targetUs: Long) {
        val clampedUs = targetUs.coerceIn(0L, _state.value.durationUs.coerceAtLeast(0L))
        _state.update { it.copy(positionUs = clampedUs) }
        val p = player
        if (p != null) {
            p.seekTo(clampedUs / MICROS_PER_MILLI)
        } else if (virtualPlayStartMonoNs != null) {
            virtualPlayStartPosUs = clampedUs
            virtualPlayStartMonoNs = SystemClock.elapsedRealtimeNanos()
        }
    }

    /** Sample the player's live media clock (or virtual timeline clock) on VSYNC ticks during playback. */
    fun syncPlayerClock() {
        val p = player
        if (p != null) {
            val posUs = p.currentPosition.coerceAtLeast(0L) * MICROS_PER_MILLI
            val durUs = p.duration.takeIf { it > 0L }?.times(MICROS_PER_MILLI) ?: _state.value.durationUs
            _state.update { it.copy(positionUs = posUs, durationUs = durUs, isPlaying = p.isPlaying) }
        } else {
            syncVirtualClock()
        }
    }

    private fun syncVirtualClock() {
        val anchorNs = virtualPlayStartMonoNs ?: return
        val elapsedUs = ((SystemClock.elapsedRealtimeNanos() - anchorNs) / NANOS_PER_MICRO).coerceAtLeast(0L)
        val durUs = _state.value.durationUs.coerceAtLeast(0L)
        val nextUs = (virtualPlayStartPosUs + elapsedUs).coerceAtMost(durUs)
        val reachedEnd = durUs <= 0L || nextUs >= durUs
        if (reachedEnd) virtualPlayStartMonoNs = null
        _state.update { it.copy(positionUs = nextUs, isPlaying = !reachedEnd) }
    }

    fun selectWidget(id: String?) {
        _state.update { s -> s.copy(selectedWidgetId = id?.takeIf { s.layout.widget(it) != null }) }
    }

    fun addElement(signal: SignalDef) {
        val newId = HudLayout.newWidgetId()
        mutateLayout { it.addWidget(signal = signal, isPortrait = _state.value.isPortrait, id = newId) }
        selectWidget(newId)
    }

    fun updateWidget(id: String, transform: (HudWidget) -> HudWidget) {
        mutateLayout { it.updateWidget(id, transform) }
    }

    fun bringSelectedForward() {
        val id = _state.value.selectedWidgetId ?: return
        mutateLayout { it.bringForward(id) }
    }

    fun sendSelectedBackward() {
        val id = _state.value.selectedWidgetId ?: return
        mutateLayout { it.sendBackward(id) }
    }

    fun duplicateSelected() {
        val id = _state.value.selectedWidgetId ?: return
        val copyId = HudLayout.newWidgetId()
        mutateLayout { it.duplicateWidget(id, newId = copyId) }
        selectWidget(copyId)
    }

    fun removeWidget(id: String) {
        mutateLayout { it.removeWidget(id) }
        _state.update { s ->
            if (s.selectedWidgetId == id) s.copy(selectedWidgetId = null) else s
        }
    }

    fun removeSelected() {
        val id = _state.value.selectedWidgetId ?: return
        removeWidget(id)
    }

    fun setSyncDelayMs(delayMs: Long) {
        mutateLayout { it.withSyncDelay(delayMs) }
    }

    fun adjustSyncDelayMs(deltaMs: Long) {
        mutateLayout { it.withSyncDelay(it.hudDelayMs + deltaMs) }
    }

    fun resetSyncDelay() = setSyncDelayMs(0L)

    fun setShowLostFrameWarning(enabled: Boolean) {
        mutateLayout { it.withShowLostFrameWarning(enabled) }
    }

    fun applyPreset(preset: HudPreset) {
        mutateLayout { it.applyPreset(preset) }
        _state.update { it.copy(selectedWidgetId = it.layout.orderedWidgets().lastOrNull()?.id) }
    }

    fun saveCurrentAsPreset(name: String) {
        val current = _state.value
        val catalog = current.catalog
        val isPortrait = current.isPortrait
        val widgets = current.layout.widgets
        scope.launch(Dispatchers.IO) {
            runCatching { presetStore.save(name, widgets) }
            val refreshed = availablePresets(catalog, isPortrait)
            _state.update { it.copy(presets = refreshed) }
        }
    }

    fun deletePreset(presetId: String) {
        val current = _state.value
        val catalog = current.catalog
        val isPortrait = current.isPortrait
        scope.launch(Dispatchers.IO) {
            runCatching { presetStore.delete(presetId) }
            val refreshed = availablePresets(catalog, isPortrait)
            _state.update { it.copy(presets = refreshed) }
        }
    }

    fun setLayoutDesignPack(packId: String?) {
        mutateLayout { it.withDesignPack(packId) }
    }

    fun importDesignPack(uri: Uri) {
        _state.update { it.copy(packMessage = "Importing design pack…", packError = false) }
        scope.launch {
            val result = designPackStore.importFromUri(app, uri)
            val refreshed = withContext(Dispatchers.IO) { designPackStore.listSummaries() }
            val presets = refreshedPresets()
            result.fold(
                onSuccess = { summary ->
                    val packLayouts = presets.filter { it.designPackId == summary.id }
                    val widgetsBefore = _state.value.layout.widgets
                    mutateLayout {
                        it.withImportedPack(summary.id, packLayouts, _state.value.catalog, _state.value.isPortrait)
                    }
                    val placed = _state.value.layout.widgets != widgetsBefore
                    _state.update {
                        it.copy(
                            designPacks = refreshed,
                            presets = presets,
                            packGeneration = designPackStore.generation,
                            packMessage = importMessage(summary.name, packLayouts.isNotEmpty(), placed),
                            packError = false,
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            designPacks = refreshed,
                            packMessage = "Pack import failed: ${err.message}",
                            packError = true,
                        )
                    }
                },
            )
        }
    }

    private suspend fun refreshedPresets(): List<HudPreset> {
        val current = _state.value
        return withContext(Dispatchers.IO) { availablePresets(current.catalog, current.isPortrait) }
    }

    private fun importMessage(packName: String, hasLayouts: Boolean, placed: Boolean): String = when {
        placed -> "Imported \"$packName\" and placed its layout"
        hasLayouts -> "Imported \"$packName\". Your elements were kept; tap a layout below to replace them."
        else -> "Imported \"$packName\""
    }

    fun deleteDesignPack(packId: String) {
        scope.launch {
            val deleted = withContext(Dispatchers.IO) { designPackStore.deletePack(packId) }
            val refreshed = withContext(Dispatchers.IO) { designPackStore.listSummaries() }
            val presets = refreshedPresets()
            if (deleted) {
                if (_state.value.layout.designPackId == packId) {
                    mutateLayout { it.withDesignPack(null) }
                }
                for (w in _state.value.layout.widgets) {
                    if (w.designPackId == packId) {
                        mutateLayout { it.updateWidget(w.id) { cw -> cw.copy(designPackId = null) } }
                    }
                }
            }
            _state.update {
                it.copy(
                    designPacks = refreshed,
                    presets = presets,
                    packGeneration = designPackStore.generation,
                    packMessage = if (deleted) "Removed pack \"$packId\"" else null,
                    packError = false,
                )
            }
        }
    }

    fun exportSampleDesignPack(uri: Uri) {
        _state.update { it.copy(packMessage = "Exporting sample .hudpack…", packError = false) }
        scope.launch {
            val result = HudDesignPackTemplate.exportSampleToUri(app, uri)
            result.fold(
                onSuccess = {
                    _state.update {
                        it.copy(
                            packMessage = "Exported sample .hudpack template",
                            packError = false,
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            packMessage = "Sample export failed: ${err.message}",
                            packError = true,
                        )
                    }
                },
            )
        }
    }

    /** Snapshot current settings and start one export job (`Export original` or `Export with HUD`). */
    fun startExport(mode: ExportMode, targetDocumentUri: Uri? = null) {
        val s = _state.value
        val files = s.files
        val manifest = s.manifest
        if (s.exporting || files == null || manifest == null) return
        pause()
        val job = TripExporter.newJobSnapshot(tripId = manifest.id, mode = mode, layout = s.layout)
        launchExport(s, files, manifest, job, targetDocumentUri)
    }

    /** Retry a failed or interrupted export from its saved layout revision and sync snapshot. */
    fun retryLastExport(targetDocumentUri: Uri? = null) {
        val s = _state.value
        val previous = s.export?.takeIf { !s.exporting && it.status != ExportStatus.SUCCEEDED } ?: return
        val files = s.files
        val manifest = s.manifest
        if (files == null || manifest == null) return
        pause()
        val retried = TripExporter.newJobSnapshot(tripId = manifest.id, mode = previous.mode, layout = previous.layout)
        launchExport(s, files, manifest, retried, targetDocumentUri)
    }

    fun cancelExport() {
        exportJob?.cancel()
    }

    /** Stream the recording's telemetry journal to [uri] as CSV or JSON. */
    fun exportDataframes(format: DataframeFormat, uri: Uri) {
        val s = _state.value
        val journal = s.journal
        if (journal == null) {
            _state.update {
                it.copy(dataframeMessage = "No telemetry journal available for this clip", dataframeError = true)
            }
            return
        }
        val manifest = s.manifest
        val catalog = s.catalog
        val delayMs = s.layout.hudDelayMs
        _state.update { it.copy(dataframeMessage = "Exporting ${format.label} dataframes…", dataframeError = false) }
        scope.launch {
            val result = TripDataframeExporter.exportToUri(
                context = app,
                uri = uri,
                format = format,
                manifest = manifest,
                journal = journal,
                catalog = catalog,
                hudDelayMs = delayMs,
            )
            result.fold(
                onSuccess = { count ->
                    _state.update {
                        it.copy(
                            dataframeMessage = "Exported $count telemetry frames as ${format.label}",
                            dataframeError = false,
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            dataframeMessage = "${format.label} export failed: ${err.message}",
                            dataframeError = true,
                        )
                    }
                },
            )
        }
    }

    override fun close() {
        exportJob?.cancel()
        val unsaved = pendingSaveLayout
        val files = _state.value.files
        if (unsaved != null && files != null) {
            pendingSaveLayout = null
            runCatching { store.saveHud(files, unsaved) }
        }
        player?.release()
        player = null
        scope.cancel()
    }

    private suspend fun loadTrip() {
        val loaded = withContext(Dispatchers.IO) { readDiskState() }
        val video = loaded?.manifest?.video
        val files = loaded?.files
        val logDurationUs = loaded?.manifest?.durationUs ?: loaded?.timeline?.endUs
        val isLogReviewable = loaded != null &&
            (loaded.manifest?.mode == TripCaptureMode.LOG_ONLY || loaded.timeline != null)
        when {
            loaded == null -> _state.update { it.copy(loading = false, error = "Trip recording could not be found") }
            video != null && files != null -> {
                _state.value = loaded.copy(
                    loading = false,
                    durationUs = video.durationUs,
                    orientedWidth = video.orientedWidth,
                    orientedHeight = video.orientedHeight,
                )
                setupPlayer(files, video)
            }
            isLogReviewable -> {
                _state.value = loaded.copy(
                    loading = false,
                    durationUs = (logDurationUs ?: 0L).coerceAtLeast(0L),
                )
            }
            else -> _state.value = loaded.copy(
                loading = false,
                error = "Clip does not contain a playable video track",
            )
        }
    }

    private fun readDiskState(): State? {
        val files = runCatching { store.files(tripId) }.getOrNull()
        val loadedManifest = files?.let(store::load)
        if (files == null || loadedManifest == null) return null
        val probed = if (loadedManifest.video == null && files.video.isFile) VideoProbe.read(files.video) else null
        val manifest = if (probed != null) {
            loadedManifest.copy(video = probed).also { runCatching { store.save(files, it) } }
        } else {
            loadedManifest
        }
        val catalog = manifest.catalogId?.let(SignalCatalogs::forId)
            ?: VehicleModel.entries.firstOrNull { it.id == manifest.vehicle }?.let(SignalCatalogs::forModel)
        val journal = files.telemetry.takeIf(File::isFile)?.bufferedReader()?.use(TelemetryJournalReader::read)
        val timeline = journal?.let { TripTimeline.build(it, catalog) }
        val isPortrait = manifest.video?.isPortrait == true
        val layout = store.loadHud(files) ?: defaultLayout(catalog, isPortrait).also {
            runCatching { store.saveHud(files, it) }
        }
        val presets = availablePresets(catalog, isPortrait)
        val packs = designPackStore.listSummaries()
        val lastExport = ExportJobStore.recoverIfInterrupted(files)
        return State(
            loading = false,
            files = files,
            manifest = manifest,
            catalog = catalog,
            journal = journal,
            timeline = timeline,
            layout = layout,
            presets = presets,
            designPacks = packs,
            packGeneration = designPackStore.generation,
            export = lastExport,
        )
    }

    /** Built-in and saved presets, then the layouts bundled in installed Design Packs. */
    private fun availablePresets(catalog: SignalCatalog?, isPortrait: Boolean): List<HudPreset> =
        presetStore.listAll(catalog, isPortrait) + designPackStore.layoutPresets(isPortrait)

    private fun defaultLayout(catalog: SignalCatalog?, isPortrait: Boolean): HudLayout =
        if (catalog != null) {
            HudLayout().applyPreset(HudPresets.starter(catalog, isPortrait))
        } else {
            HudLayout().applyPreset(HudPresets.blank())
        }

    private fun setupPlayer(files: TripFiles, video: VideoInfo) {
        val exo = ExoPlayer.Builder(app).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            addListener(
                object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        syncPlayerClock()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        syncPlayerClock()
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        if (videoSize.width > 0 && videoSize.height > 0) {
                            _state.update {
                                it.copy(orientedWidth = videoSize.width, orientedHeight = videoSize.height)
                            }
                        }
                    }
                },
            )
            setMediaItem(MediaItem.fromUri(Uri.fromFile(files.video)))
            prepare()
        }
        player = exo
        _state.update {
            it.copy(
                durationUs = video.durationUs,
                orientedWidth = video.orientedWidth,
                orientedHeight = video.orientedHeight,
            )
        }
    }

    private fun mutateLayout(transform: (HudLayout) -> HudLayout) {
        var next: HudLayout? = null
        _state.update { current ->
            val updated = transform(current.layout)
            next = updated
            current.copy(layout = updated)
        }
        val files = _state.value.files
        val toSave = next
        if (files == null || toSave == null) return
        pendingSaveLayout = toSave
        if (saveJob?.isActive != true) {
            saveJob = scope.launch(Dispatchers.IO) {
                withContext(NonCancellable) {
                    saveMutex.withLock {
                        while (true) {
                            val snapshot = pendingSaveLayout ?: break
                            pendingSaveLayout = null
                            runCatching { store.saveHud(files, snapshot) }
                        }
                    }
                }
            }
        }
    }

    private fun launchExport(
        current: State,
        files: TripFiles,
        manifest: TripManifest,
        job: ExportJobSnapshot,
        targetDocumentUri: Uri?,
    ) {
        val request = TripExportRequest(
            files = files,
            manifest = manifest,
            catalog = current.catalog,
            journal = current.journal,
            timeline = current.timeline,
            layoutSnapshot = job.layout,
        )
        _state.update { it.copy(export = job) }
        exportJob = scope.launch {
            TripExporter.export(app, request, job, targetDocumentUri) { progress ->
                _state.update { it.copy(export = progress) }
            }
        }
    }

    private companion object {
        const val MICROS_PER_MILLI = 1_000L
        const val NANOS_PER_MICRO = 1_000L
        const val DEFAULT_VIDEO_W = 1920
        const val DEFAULT_VIDEO_H = 1080
    }
}
