// Process bootstrap.
//
// Everything here is process-wide and must be in place whichever component
// Android starts first. It used to run in MainActivity.onCreate, so a process
// started by BootReceiver or VehiclePresenceService (no Activity) had no
// drivers registered: DriverRegistry handed a Jupiter the generic driver, and
// the log sink and ride log were attached only once RideService came up.

package dev.tvsopen

import android.app.Application
import dev.tvsopen.bikelog.BikeLogManager
import dev.tvsopen.log.Log
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.session.Session
import java.io.File

class TvsApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Nucleus.init()
        // The rotating file sink goes up before anything logs, so records from
        // a receiver or a service started with no UI still reach the file.
        Log.enableFileSink(File(filesDir, "logs"))
        // Ride history and the parked spot must be available even when the
        // process is started from boot or companion presence.
        Session.attachRideLog(this)
        Session.loadParked(this)
        // Restore the riding state so the toggle reflects what survived a
        // restart rather than silently reverting to off.
        Session.setRideMode(RidePrefs.load(this).rideMode)
        // Index any saved (or crash-interrupted) per-motorcycle compressed logs.
        BikeLogManager.shared(this)
    }
}
