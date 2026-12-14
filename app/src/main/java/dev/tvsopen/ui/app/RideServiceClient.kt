package dev.tvsopen.ui.app

import android.content.Context
import android.content.Intent
import android.widget.Toast
import dev.tvsopen.log.Log
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.transport.RideService

/**
 * Builds and sends the intents that drive [RideService].
 *
 * Holds only the application context, so it can live in a ViewModel. Asking
 * for a missing permission is not its job: that needs an activity, and the
 * callers that can be missing one ([connect], from the activity) check first.
 */
internal class RideServiceClient(context: Context) {

    private val ctx = context.applicationContext

    /**
     * Ask the ride service to do something.
     *
     * Guarded on the Bluetooth permissions, and the guard is not optional.
     * `RideService` is a `connectedDevice` foreground service, which Android
     * refuses unless `BLUETOOTH_CONNECT` or `BLUETOOTH_SCAN` is **granted**.
     * Without this check the sequence is:
     *
     *   startForegroundService -> service onCreate -> startForeground throws
     *   SecurityException -> caught and logged -> service never calls
     *   startForeground -> ~10s later Android kills the app with
     *   `ForegroundServiceDidNotStartInTimeException`.
     *
     * Five of those, observed on device. Catching the exception in the service
     * stopped the *service* crashing but left the app to die instead, ten
     * seconds later, with a stack trace pointing at a Compose tap handler rather
     * than at the permission that was actually missing. Check before starting.
     *
     * Every action other than connect is a no-op in the service without a
     * link, and starting the service for one posts the foreground notification
     * for nothing, so callers send these only while a link is live.
     */
    fun send(action: String) {
        if (!BlePermissions.granted(ctx)) {
            Log.w(TAG, "refusing to start $action: Bluetooth not granted")
            Toast.makeText(ctx, "Grant Bluetooth permission first", Toast.LENGTH_LONG).show()
            return
        }
        runCatching { ctx.startForegroundService(Intent(ctx, RideService::class.java).setAction(action)) }
            .onFailure {
                Log.w(TAG, "could not start ride service: ${it.message}")
                Toast.makeText(ctx, "Ride service not running", Toast.LENGTH_LONG).show()
            }
    }

    /** Start the service on a link to [address]. The caller has checked Bluetooth. */
    fun connect(address: String, model: VehicleModel) {
        runCatching {
            ctx.startForegroundService(RideService.connectIntent(ctx, address, model.name))
        }.onFailure {
            Toast.makeText(ctx, "Could not start the ride service", Toast.LENGTH_LONG).show()
        }
    }

    /** Tear the link down and stop the service, via the service's own action. */
    fun disconnect() = send(RideService.ACTION_DISCONNECT)

    /**
     * Stop the service if it is running; a no-op if it is not.
     *
     * Unlike [disconnect] this never *starts* the service, so it is the way to
     * stop one that has no live link (idling, or between reconnect attempts)
     * without posting a foreground notification first. `onDestroy` runs the
     * same teardown as the disconnect action.
     */
    fun stop() {
        runCatching { ctx.stopService(Intent(ctx, RideService::class.java)) }
            .onFailure { Log.w(TAG, "could not stop ride service: ${it.message}") }
    }

    private companion object {
        const val TAG = "MainActivity"
    }
}
