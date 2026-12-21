package dev.tvsopen.trip

import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import android.util.SizeF
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Quality
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Raw hardware characteristics of one standalone or physical camera sensor, pure for JVM testing. */
@Suppress("LongParameterList") // immutable hardware probe snapshot for pure lens classification
internal data class RawSensorSpec(
    val cameraId: String,
    val facing: TripLensFacing,
    val focalLengthMm: Float?,
    val sensorWidthMm: Float?,
    val sensorHeightMm: Float?,
    val isBackwardCompatible: Boolean = true,
    val hasVideoOutput: Boolean = true,
    val maxVideoWidth: Int = UHD_MIN_WIDTH,
    val maxVideoHeight: Int = UHD_MIN_HEIGHT,
    val aeFpsRanges: Set<IntRange> = emptySet(),
) {
    val isColorVideoCapable: Boolean
        get() = isBackwardCompatible && hasVideoOutput

    val focalLength35mm: Double?
        get() {
            val f = focalLengthMm?.takeIf { it > 0f } ?: return null
            val w = sensorWidthMm?.takeIf { it > 0f } ?: return null
            val h = sensorHeightMm?.takeIf { it > 0f } ?: return null
            val diag = hypot(w.toDouble(), h.toDouble())
            return if (diag > MIN_SENSOR_DIAG_MM) f.toDouble() * FULL_FRAME_DIAG_MM / diag else null
        }

    companion object {
        const val UHD_MIN_WIDTH = 3840
        const val UHD_MIN_HEIGHT = 2160
        private const val FULL_FRAME_DIAG_MM = 43.266615305567875 // hypot(36.0, 24.0)
        private const val MIN_SENSOR_DIAG_MM = 0.5
    }
}

/** Raw probe of one logical entry from `ProcessCameraProvider.availableCameraInfos`. */
internal data class RawLogicalCameraSpec(
    val logicalSensor: RawSensorSpec,
    val supportedQualities: Set<TripVideoQuality>,
    val physicalSensors: List<RawSensorSpec> = emptyList(),
)

/** Per-lens hardware video capabilities resolved during CameraX probing. */
internal data class ProbedLensProfile(
    val lens: TripCameraLens,
    val qualities: Set<TripVideoQuality>,
    val aeFpsRanges: Set<IntRange>,
)

/** Complete multi-lens discovery result for the device. */
internal data class ProbedCameraSystem(
    val lenses: List<TripCameraLens>,
    val profilesById: Map<String, ProbedLensProfile>,
) {
    fun capabilitiesFor(lensId: String?): SupportedVideoCapabilities {
        val active = lenses.firstOrNull { it.id == lensId }
            ?: lenses.firstOrNull { it.isDefaultBack }
            ?: lenses.firstOrNull()
        val profile = active?.let { profilesById[it.id] }
        return if (profile != null) {
            SupportedVideoCapabilities.fromCamera(
                supportedQualities = profile.qualities,
                aeFpsRanges = profile.aeFpsRanges,
                lenses = lenses,
            )
        } else {
            SupportedVideoCapabilities(lenses = lenses, probed = lenses.isNotEmpty())
        }
    }
}

/**
 * Pure JVM builder that turns raw logical + physical Camera2 specs into an
 * ordered, deduplicated list of selectable optical lenses (zero zoom).
 */
@Suppress("TooManyFunctions") // cohesive optical classification, deduplication, and label disambiguation
internal object TripCameraLensCatalog {
    private const val ULTRAWIDE_MAX_35MM = 20.0
    private const val TELEPHOTO_MIN_35MM = 42.0
    private const val ULTRAWIDE_MAX_RATIO = 0.80
    private const val TELEPHOTO_MIN_RATIO = 1.45
    private const val FOCAL_MATCH_EPSILON = 0.15f
    private const val DEFAULT_WIDE_35MM = 25.0
    private const val FHD_MIN_W = 1920
    private const val FHD_MIN_H = 1080
    private const val HD_MIN_W = 1280
    private const val HD_MIN_H = 720

    fun buildSystem(logicalCameras: List<RawLogicalCameraSpec>): ProbedCameraSystem {
        val standaloneIds = logicalCameras.map { it.logicalSensor.cameraId }.toSet()
        val candidates = ArrayList<CandidateLens>()

        for (logical in logicalCameras) {
            if (!logical.logicalSensor.isColorVideoCapable) continue
            val validPhysicals = logical.physicalSensors.filter { it.isColorVideoCapable }
            if (validPhysicals.size >= 2) {
                appendPhysicalSubLenses(logical, validPhysicals, standaloneIds, candidates)
            } else {
                candidates += CandidateLens(
                    logicalCameraId = logical.logicalSensor.cameraId,
                    physicalCameraId = null,
                    sensor = logical.logicalSensor,
                    qualities = logical.supportedQualities,
                    isLogicalPrimaryCandidate = logical.logicalSensor.facing == TripLensFacing.BACK,
                )
            }
        }

        val ordered = classifyAndOrder(candidates)
        val byId = ordered.associate { it.lens.id to it }
        return ProbedCameraSystem(
            lenses = ordered.map { it.lens },
            profilesById = byId,
        )
    }

    private fun appendPhysicalSubLenses(
        logical: RawLogicalCameraSpec,
        physicals: List<RawSensorSpec>,
        standaloneIds: Set<String>,
        out: MutableList<CandidateLens>,
    ) {
        val primaryPhysId = pickPrimaryPhysicalSensor(logical.logicalSensor, physicals)?.cameraId
        for (phys in physicals) {
            val exposedSeparately = phys.cameraId in standaloneIds && phys.cameraId != logical.logicalSensor.cameraId
            if (!exposedSeparately) {
                out += CandidateLens(
                    logicalCameraId = logical.logicalSensor.cameraId,
                    physicalCameraId = phys.cameraId,
                    sensor = phys,
                    qualities = filterQualitiesForSensorSize(logical.supportedQualities, phys),
                    isLogicalPrimaryCandidate = logical.logicalSensor.facing == TripLensFacing.BACK &&
                        phys.cameraId == primaryPhysId,
                )
            }
        }
    }

    private fun pickPrimaryPhysicalSensor(
        logicalSensor: RawSensorSpec,
        physicals: List<RawSensorSpec>,
    ): RawSensorSpec? {
        val logicalFocal = logicalSensor.focalLengthMm
        val exactMatch = if (logicalFocal != null) {
            physicals.minByOrNull { phys ->
                phys.focalLengthMm?.let { abs(it - logicalFocal) } ?: Float.MAX_VALUE
            }?.takeIf { phys ->
                phys.focalLengthMm != null && abs(phys.focalLengthMm - logicalFocal) <= FOCAL_MATCH_EPSILON
            }
        } else {
            null
        }
        return exactMatch ?: physicals.minByOrNull { phys ->
            abs((phys.focalLength35mm ?: DEFAULT_WIDE_35MM) - DEFAULT_WIDE_35MM)
        }
    }

    private fun filterQualitiesForSensorSize(
        parentQualities: Set<TripVideoQuality>,
        sensor: RawSensorSpec,
    ): Set<TripVideoQuality> {
        val longSide = maxOf(sensor.maxVideoWidth, sensor.maxVideoHeight)
        val shortSide = minOf(sensor.maxVideoWidth, sensor.maxVideoHeight)
        val filtered = parentQualities.filterTo(LinkedHashSet()) { q ->
            when (q) {
                TripVideoQuality.UHD ->
                    longSide >= RawSensorSpec.UHD_MIN_WIDTH && shortSide >= RawSensorSpec.UHD_MIN_HEIGHT
                TripVideoQuality.FHD -> longSide >= FHD_MIN_W && shortSide >= FHD_MIN_H
                TripVideoQuality.HD -> longSide >= HD_MIN_W && shortSide >= HD_MIN_H
                TripVideoQuality.SD -> true
            }
        }
        return filtered.ifEmpty { setOf(TripVideoQuality.FHD).intersect(parentQualities).ifEmpty { parentQualities } }
    }

    private fun classifyAndOrder(candidates: List<CandidateLens>): List<ProbedLensProfile> {
        if (candidates.isEmpty()) return emptyList()
        val backCandidates = candidates.filter { it.sensor.facing == TripLensFacing.BACK }
        val defaultBack = backCandidates.firstOrNull { it.isLogicalPrimaryCandidate }
            ?: backCandidates.minByOrNull { abs((it.sensor.focalLength35mm ?: DEFAULT_WIDE_35MM) - DEFAULT_WIDE_35MM) }
        val refBackFocalMm = defaultBack?.sensor?.focalLengthMm

        val sorted = candidates.sortedWith(
            compareBy<CandidateLens>(
                { facingOrder(it.sensor.facing) },
                { sortFocalKey(it.sensor) },
                { it.logicalCameraId },
                { it.physicalCameraId.orEmpty() },
            ),
        )

        val preliminary = sorted.map { cand ->
            val isDefault = cand === defaultBack
            val category = classifyCategory(cand.sensor, isDefault, refBackFocalMm)
            val eq35 = cand.sensor.focalLength35mm?.roundToInt()
            PreliminaryLens(cand, category, eq35, isDefault)
        }
        return disambiguateLabels(preliminary)
    }

    private fun classifyCategory(
        sensor: RawSensorSpec,
        isDefaultBack: Boolean,
        referenceBackFocalMm: Float?,
    ): TripLensCategory = when {
        sensor.facing == TripLensFacing.FRONT -> TripLensCategory.FRONT
        sensor.facing == TripLensFacing.EXTERNAL -> TripLensCategory.EXTERNAL
        isDefaultBack -> TripLensCategory.WIDE
        else -> classifyRearFocalCategory(sensor.focalLength35mm, sensor.focalLengthMm, referenceBackFocalMm)
    }

    private fun classifyRearFocalCategory(
        eq35: Double?,
        focalMm: Float?,
        refFocalMm: Float?,
    ): TripLensCategory = when {
        eq35 != null && eq35 <= ULTRAWIDE_MAX_35MM -> TripLensCategory.ULTRAWIDE
        eq35 != null && eq35 >= TELEPHOTO_MIN_35MM -> TripLensCategory.TELEPHOTO
        eq35 != null -> TripLensCategory.WIDE
        focalMm != null && refFocalMm != null && refFocalMm > 0f -> {
            val ratio = focalMm.toDouble() / refFocalMm.toDouble()
            when {
                ratio <= ULTRAWIDE_MAX_RATIO -> TripLensCategory.ULTRAWIDE
                ratio >= TELEPHOTO_MIN_RATIO -> TripLensCategory.TELEPHOTO
                else -> TripLensCategory.WIDE
            }
        }
        else -> TripLensCategory.WIDE
    }

    private fun disambiguateLabels(items: List<PreliminaryLens>): List<ProbedLensProfile> {
        val countsByCategory = items.groupingBy { it.category }.eachCount()
        val seenIndexByCategory = HashMap<TripLensCategory, Int>()
        val usedLabels = HashSet<String>()

        return items.map { item ->
            val duplicateCategory = (countsByCategory[item.category] ?: 0) > 1
            val idx = (seenIndexByCategory[item.category] ?: 0) + 1
            seenIndexByCategory[item.category] = idx

            val rawLabel = when {
                !duplicateCategory -> item.category.baseLabel
                item.focalLength35mm != null -> "${item.category.baseLabel} ${item.focalLength35mm}mm"
                else -> "${item.category.baseLabel} $idx"
            }
            val finalLabel = if (usedLabels.add(rawLabel)) {
                rawLabel
            } else {
                "${item.category.baseLabel} $idx"
            }
            val lensId = buildStableLensId(
                facing = item.candidate.sensor.facing,
                logicalId = item.candidate.logicalCameraId,
                physicalId = item.candidate.physicalCameraId,
            )
            ProbedLensProfile(
                lens = TripCameraLens(
                    id = lensId,
                    logicalCameraId = item.candidate.logicalCameraId,
                    physicalCameraId = item.candidate.physicalCameraId,
                    facing = item.candidate.sensor.facing,
                    category = item.category,
                    label = finalLabel,
                    focalLength35mm = item.focalLength35mm,
                    isDefaultBack = item.isDefaultBack,
                ),
                qualities = item.candidate.qualities,
                aeFpsRanges = item.candidate.sensor.aeFpsRanges,
            )
        }
    }

    private fun buildStableLensId(facing: TripLensFacing, logicalId: String, physicalId: String?): String {
        val prefix = when (facing) {
            TripLensFacing.BACK -> "back"
            TripLensFacing.FRONT -> "front"
            TripLensFacing.EXTERNAL -> "ext"
        }
        return if (physicalId != null) {
            "$prefix:phys:$logicalId:$physicalId"
        } else {
            "$prefix:log:$logicalId"
        }
    }

    private fun facingOrder(facing: TripLensFacing): Int = when (facing) {
        TripLensFacing.BACK -> 0
        TripLensFacing.FRONT -> 1
        TripLensFacing.EXTERNAL -> 2
    }

    private fun sortFocalKey(sensor: RawSensorSpec): Double =
        sensor.focalLength35mm ?: sensor.focalLengthMm?.toDouble() ?: Double.MAX_VALUE

    private data class CandidateLens(
        val logicalCameraId: String,
        val physicalCameraId: String?,
        val sensor: RawSensorSpec,
        val qualities: Set<TripVideoQuality>,
        val isLogicalPrimaryCandidate: Boolean,
    )

    private data class PreliminaryLens(
        val candidate: CandidateLens,
        val category: TripLensCategory,
        val focalLength35mm: Int?,
        val isDefaultBack: Boolean,
    )
}

/**
 * CameraX + Camera2 hardware integration for discovering physical/logical
 * lenses and binding `Preview` + `VideoCapture` directly to the chosen sensor
 * without digital zoom or zoom-driven lens switching.
 */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
internal object TripCameraLensHardware {

    fun probe(provider: ProcessCameraProvider): ProbedCameraSystem {
        val logicalSpecs = provider.availableCameraInfos.mapNotNull(::probeLogicalCamera)
        return TripCameraLensCatalog.buildSystem(logicalSpecs)
    }

    fun selectorFor(lens: TripCameraLens?): CameraSelector {
        if (lens == null) return CameraSelector.DEFAULT_BACK_CAMERA
        return CameraSelector.Builder()
            .addCameraFilter { infos ->
                val exact = infos.filter { info ->
                    runCatching { Camera2CameraInfo.from(info).cameraId == lens.logicalCameraId }.getOrDefault(false)
                }
                exact.ifEmpty {
                    infos.filter { info ->
                        val c2 = runCatching { Camera2CameraInfo.from(info) }.getOrNull()
                        lensFacingOf(c2, info) == lens.facing
                    }
                }
            }
            .build()
    }

    fun buildPreview(lens: TripCameraLens?, pinPhysicalCamera: Boolean = true): Preview {
        val builder = Preview.Builder()
        val physId = lens?.physicalCameraId?.takeIf { pinPhysicalCamera }
        if (physId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Camera2Interop.Extender(builder).setPhysicalCameraId(physId)
        }
        return builder.build()
    }

    fun buildImageCapture(
        lens: TripCameraLens?,
        rotation: Int,
        pinPhysicalCamera: Boolean = true,
    ): ImageCapture {
        val builder = ImageCapture.Builder().setTargetRotation(rotation)
        val physId = lens?.physicalCameraId?.takeIf { pinPhysicalCamera }
        if (physId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Camera2Interop.Extender(builder).setPhysicalCameraId(physId)
        }
        return builder.build()
    }

    fun buildVideoCapture(
        recorder: Recorder,
        fpsRange: IntRange,
        lens: TripCameraLens?,
        pinPhysicalCamera: Boolean = true,
    ): VideoCapture<Recorder> {
        val builder = VideoCapture.Builder(recorder)
            .setTargetFrameRate(Range(fpsRange.first, fpsRange.last))
        val physId = lens?.physicalCameraId?.takeIf { pinPhysicalCamera }
        if (physId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Camera2Interop.Extender(builder).setPhysicalCameraId(physId)
        }
        return builder.build()
    }

    private fun probeLogicalCamera(info: CameraInfo): RawLogicalCameraSpec? = runCatching {
        val c2 = Camera2CameraInfo.from(info)
        val logicalSensor = readSensorSpec(c2.cameraId, info, c2)
        val rawQualities = Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
        val qualities = rawQualities.mapNotNull(::fromCameraQuality).toSet()

        val physicalSpecs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.physicalCameraInfos.mapNotNull { physInfo ->
                runCatching {
                    val physC2 = Camera2CameraInfo.from(physInfo)
                    readSensorSpec(physC2.cameraId, physInfo, physC2)
                }.getOrNull()
            }
        } else {
            emptyList()
        }
        RawLogicalCameraSpec(
            logicalSensor = logicalSensor,
            supportedQualities = qualities,
            physicalSensors = physicalSpecs,
        )
    }.getOrNull()

    private fun readSensorSpec(
        cameraId: String,
        info: CameraInfo,
        c2: Camera2CameraInfo,
    ): RawSensorSpec {
        val facing = lensFacingOf(c2, info)
        val focals = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val physicalSize: SizeF? = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val caps = c2.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        val backwardCompatible = caps == null ||
            caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)

        val streamMap = c2.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val videoSizes: Array<Size> = streamMap?.getOutputSizes(MediaRecorder::class.java)
            ?: streamMap?.getOutputSizes(SurfaceTexture::class.java)
            ?: emptyArray()
        val hasVideo = streamMap == null || videoSizes.isNotEmpty()
        val maxSize = videoSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }

        val aeRanges = info.supportedFrameRateRanges.map { it.lower..it.upper }.toSet()
        return RawSensorSpec(
            cameraId = cameraId,
            facing = facing,
            focalLengthMm = focals?.firstOrNull(),
            sensorWidthMm = physicalSize?.width,
            sensorHeightMm = physicalSize?.height,
            isBackwardCompatible = backwardCompatible,
            hasVideoOutput = hasVideo,
            maxVideoWidth = maxSize?.width ?: RawSensorSpec.UHD_MIN_WIDTH,
            maxVideoHeight = maxSize?.height ?: RawSensorSpec.UHD_MIN_HEIGHT,
            aeFpsRanges = aeRanges,
        )
    }

    private fun lensFacingOf(c2: Camera2CameraInfo?, info: CameraInfo): TripLensFacing =
        when (c2?.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)) {
            CameraMetadata.LENS_FACING_FRONT -> TripLensFacing.FRONT
            CameraMetadata.LENS_FACING_EXTERNAL -> TripLensFacing.EXTERNAL
            CameraMetadata.LENS_FACING_BACK -> TripLensFacing.BACK
            else -> if (info.lensFacing == CameraSelector.LENS_FACING_FRONT) {
                TripLensFacing.FRONT
            } else {
                TripLensFacing.BACK
            }
        }

    private fun fromCameraQuality(quality: Quality): TripVideoQuality? = when (quality) {
        Quality.SD -> TripVideoQuality.SD
        Quality.HD -> TripVideoQuality.HD
        Quality.FHD -> TripVideoQuality.FHD
        Quality.UHD -> TripVideoQuality.UHD
        else -> null
    }
}
