// Nucleus / wiring.
//
// Registers drivers at startup and exposes the single live session.
// Kept deliberately small: the model-specific knowledge is all in the drivers.

package dev.tvsopen

import dev.tvsopen.protocol.DriverRegistry
import dev.tvsopen.protocol.JupiterDriver
import dev.tvsopen.protocol.NtorqDriver
import dev.tvsopen.protocol.RoninU368Driver
import dev.tvsopen.protocol.VehicleModel

object Nucleus {
    fun init() {
        // Raider uses the Ntorq driver. Models without a dedicated driver
        // fall through to the framing-only GenericDriver.
        for (m in VehicleModel.entries.filter { it.sharesNtorqProtocol() }) {
            DriverRegistry.register(NtorqDriver(m))
        }
        // Jupiter 110/125 have a second, independent transcription now (the
        // Scoot protocol spec). The wire protocol is the same for both
        // variants; only the fuel-byte gate differs.
        DriverRegistry.register(JupiterDriver(VehicleModel.JUPITER_110))
        DriverRegistry.register(JupiterDriver(VehicleModel.JUPITER_125))
        DriverRegistry.register(RoninU368Driver)
    }

    fun describe() = VehicleModel.entries.map { model ->
        val d = DriverRegistry.forModel(model)
        model to d.confidence()
    }
}