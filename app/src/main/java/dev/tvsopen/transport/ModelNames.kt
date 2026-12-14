package dev.tvsopen.transport

import dev.tvsopen.protocol.VehicleModel

/**
 * A stored or intent-carried `VehicleModel` enum name back to the model, or
 * null when it is absent or not a current entry.
 */
internal fun vehicleModelOrNull(name: String?): VehicleModel? =
    name?.let { runCatching { VehicleModel.valueOf(it) }.getOrNull() }
