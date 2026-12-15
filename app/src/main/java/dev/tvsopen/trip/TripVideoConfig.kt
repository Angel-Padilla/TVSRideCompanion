package dev.tvsopen.trip

/**
 * Rear-camera resolution tiers offered in Trip Record.
 *
 * Mapped to CameraX `Quality` constants in [TripCaptureController]; kept pure
 * here so capability resolution and preference persistence run in JVM tests.
 */
enum class TripVideoQuality(
    val id: String,
    val shortLabel: String,
    val detailLabel: String,
) {
    SD(id = "480p", shortLabel = "480p", detailLabel = "SD"),
    HD(id = "720p", shortLabel = "720p", detailLabel = "HD"),
    FHD(id = "1080p", shortLabel = "1080p", detailLabel = "FHD"),
    UHD(id = "2160p", shortLabel = "4K", detailLabel = "UHD"),
    ;

    companion object {
        val DEFAULT = FHD

        fun fromId(id: String?): TripVideoQuality =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Target capture frame rates offered in Trip Record. */
enum class TripFrameRate(
    val fps: Int,
    val label: String,
) {
    FPS_24(fps = 24, label = "24 fps"),
    FPS_30(fps = 30, label = "30 fps"),
    FPS_60(fps = 60, label = "60 fps"),
    ;

    companion object {
        val DEFAULT = FPS_30

        fun fromFps(fps: Int): TripFrameRate =
            entries.firstOrNull { it.fps == fps } ?: DEFAULT
    }
}

/** Rider-selected video quality and target frame rate. */
data class TripVideoSettings(
    val quality: TripVideoQuality = TripVideoQuality.DEFAULT,
    val frameRate: TripFrameRate = TripFrameRate.DEFAULT,
) {
    val summaryLabel: String
        get() = "${quality.shortLabel} · ${frameRate.label}"
}

/**
 * Video qualities and target frame rates supported by the device's rear camera.
 *
 * Before CameraX finishes probing hardware ([probed] == false), the defaults
 * remain selectable; once probed, unsupported tiers are disabled and any saved
 * preference outside the supported set resolves cleanly via [resolve].
 */
data class SupportedVideoCapabilities(
    val qualities: Set<TripVideoQuality> = TripVideoQuality.entries.toSet(),
    val frameRates: Set<TripFrameRate> = TripFrameRate.entries.toSet(),
    val probed: Boolean = false,
) {
    fun resolve(desired: TripVideoSettings): TripVideoSettings {
        val resolvedQuality = when {
            desired.quality in qualities -> desired.quality
            TripVideoQuality.DEFAULT in qualities -> TripVideoQuality.DEFAULT
            else -> TripVideoQuality.entries.lastOrNull { it in qualities } ?: TripVideoQuality.DEFAULT
        }
        val resolvedFps = when {
            desired.frameRate in frameRates -> desired.frameRate
            TripFrameRate.DEFAULT in frameRates -> TripFrameRate.DEFAULT
            else -> TripFrameRate.entries.firstOrNull { it in frameRates } ?: TripFrameRate.DEFAULT
        }
        return TripVideoSettings(quality = resolvedQuality, frameRate = resolvedFps)
    }

    companion object {
        fun fromCamera(
            supportedQualities: Set<TripVideoQuality>,
            aeFpsRanges: Collection<IntRange>,
        ): SupportedVideoCapabilities {
            val qualities = supportedQualities.ifEmpty { setOf(TripVideoQuality.DEFAULT) }
            val rates = TripFrameRate.entries
                .filter { rate -> aeFpsRanges.any { range -> range.last == rate.fps } }
                .toSet()
                .ifEmpty {
                    TripFrameRate.entries
                        .filter { rate -> aeFpsRanges.any { range -> rate.fps in range } }
                        .toSet()
                }
                .ifEmpty { setOf(TripFrameRate.DEFAULT) }
            return SupportedVideoCapabilities(
                qualities = qualities,
                frameRates = rates,
                probed = true,
            )
        }

        /**
         * Pick the best AE FPS range advertised by the camera for [targetFps],
         * preferring a fixed `[fps, fps]` range so frame pacing stays steady.
         */
        fun bestAeFpsRange(targetFps: Int, aeFpsRanges: Collection<IntRange>): IntRange {
            val exactFixed = aeFpsRanges.firstOrNull { it.first == targetFps && it.last == targetFps }
            val matchingUpper = aeFpsRanges
                .filter { it.last == targetFps }
                .maxByOrNull { it.first }
            val containing = aeFpsRanges
                .filter { targetFps in it }
                .minByOrNull { it.last - it.first }
            return exactFixed ?: matchingUpper ?: containing ?: (targetFps..targetFps)
        }
    }
}
