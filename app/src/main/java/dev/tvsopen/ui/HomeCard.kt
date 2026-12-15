// User-configurable Home screen cards.
//
// A card's default visibility depends on the vehicle: the Ntorq 125 has no
// verified find-my packet, so that card starts hidden there. The rider can
// still switch any supported card on or off in More -> Home screen.

package dev.tvsopen.ui

import dev.tvsopen.protocol.DriverRegistry
import dev.tvsopen.protocol.VehicleModel

enum class HomeCard(val key: String, val label: String) {
    SHORTCUTS("shortcuts", "Overview / Last parked shortcuts"),
    CONNECT("connect", "Connect card"),
    RIDE_MODE("ride_mode", "Ride mode"),
    MIRROR_NAV("mirror_nav", "Mirror navigation"),
    TRIP_RECORD("trip_record", "Trip record"),
    FIND_MY("find_my", "Find My Scooter"),
    PARKED("parked", "Last parked"),
    LINK("link", "Link status"),
    ;

    companion object {
        /**
         * Cards that make sense for this model at all, derived from the
         * driver's own capabilities so the UI can never offer a feature the
         * selected driver cannot perform (the generic driver reports both
         * navigation and find-my as unsupported).
         */
        fun supported(model: VehicleModel): Set<HomeCard> {
            val driver = DriverRegistry.forModel(model)
            val caps = driver.capabilities
            return entries.filter { card ->
                when (card) {
                    MIRROR_NAV -> caps.navigationHud
                    FIND_MY -> caps.findMyScooter
                    // Recording needs the model's telemetry catalog for the HUD.
                    TRIP_RECORD -> driver.signalCatalog != null
                    else -> true
                }
            }.toSet()
        }

        /** Defaults before the rider changes anything in settings. */
        fun defaults(model: VehicleModel): Set<HomeCard> = supported(model)

        fun fromKeys(keys: Set<String>): Set<HomeCard> =
            entries.filter { it.key in keys }.toSet()
    }
}
