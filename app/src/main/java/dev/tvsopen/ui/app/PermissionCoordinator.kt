package dev.tvsopen.ui.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import dev.tvsopen.log.Log
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.transport.PermissionContinuation

/** The runtime permissions Bluetooth needs on this Android version. */
internal object BlePermissions {
    fun required(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    /** True when every runtime BLE permission is already granted. */
    fun granted(ctx: Context): Boolean = required().all {
        ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * The runtime-permission request sequence and what happens after each answer.
 *
 * Construct it as a field initializer of the activity: the constructor
 * registers the Activity Result launcher, and registration must happen before
 * the activity is `STARTED`.
 *
 * @param execute runs an operation that was waiting on Bluetooth, and the
 *   first-run continuation (open the scanner, or reconnect the remembered
 *   cluster).
 * @param onBlePermanentlyDenied Bluetooth was denied with "never ask again";
 *   the UI shows the path to system settings.
 */
internal class PermissionCoordinator(
    private val activity: ComponentActivity,
    private val execute: (PendingOp) -> Unit,
    private val onBlePermanentlyDenied: () -> Unit,
) {
    private var pendingOp: PendingOp? = null

    private val launcher =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            onResult(it)
        }

    private fun onResult(granted: Map<String, Boolean>) {
        // Whatever was granted or refused, the first-run set is now answered.
        // Recording it here rather than only when everything is granted means a
        // rider who declines the phone permissions is not asked again on every
        // launch, and one who accepts is asked for the rest.
        val wasFirstRun = isFirstRun
        if (wasFirstRun) markFirstRunComplete()

        val denied = granted.filterValues { !it }.keys
        if (denied.isNotEmpty()) {
            Log.i(TAG, "declined: ${denied.joinToString()}")
        }

        // Permanently denied BLE ("never ask again") can never be
        // re-asked: show the path to system settings instead of a
        // silent dead-end on every Connect tap.
        val bleDenied = denied.filter {
            it == Manifest.permission.BLUETOOTH_CONNECT ||
                it == Manifest.permission.BLUETOOTH_SCAN ||
                it == Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (bleDenied.any { !activity.shouldShowRequestPermissionRationale(it) }) {
            onBlePermanentlyDenied()
        }

        // The caller-ID mirror switch must not stay On without its
        // permissions. Declining any of the three — at first run, or in
        // the More toggle's re-ask — reverts the pref (the switch observes
        // it). Toggling on again re-asks only what is still missing, so a
        // partial grant is recoverable.
        val callerIdDenied = denied.any {
            it == Manifest.permission.READ_PHONE_STATE ||
                it == Manifest.permission.READ_CONTACTS ||
                it == Manifest.permission.READ_CALL_LOG
        }
        if (callerIdDenied) {
            val ridePrefs = RidePrefs.load(activity)
            if (ridePrefs.mirrorPhoneCalls) {
                ridePrefs.mirrorPhoneCalls = false
                Log.i(TAG, "caller-ID permission declined; call mirroring off")
            }
        }

        // A permission request can be initiated by Scan or a specific
        // connect, not only by first launch. Resume that exact operation;
        // falling through to the first-run remembered-device route made a
        // revoked-permission Scan tap connect to the old bike.
        val op = pendingOp
        pendingOp = null
        val continuation: (() -> Unit)? = op?.let { pending -> { execute(pending) } }
        if (PermissionContinuation.consume(hasBlePermission(), continuation)) return

        // Connect if the permissions needed for BLE were granted, even if
        // the optional phone/contact grants were declined. The initial
        // implementation required every requested permission, which made
        // declining caller-ID permissions prevent scooter connection.
        if (wasFirstRun && hasBlePermission()) execute(afterFirstRun())
    }

    /** With no remembered scooter, scan; with one, reconnect directly. Never scan first. */
    private fun afterFirstRun(): PendingOp =
        if (RidePrefs.load(activity).lastAddress.isNullOrBlank()) PendingOp.OpenScanner
        else PendingOp.ConnectRemembered

    /**
     * Whether this is the first launch, so every permission can be asked at once.
     *
     * Recorded **after** the permission dialog returns rather than before, so a
     * launch that is killed mid-dialog asks again next time instead of
     * recording a set of permissions that were never actually answered.
     */
    val isFirstRun: Boolean
        get() = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_FIRST_RUN, true)

    private fun markFirstRunComplete() {
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FIRST_RUN, false).apply()
    }

    fun hasBlePermission(): Boolean = BlePermissions.granted(activity)

    /**
     * Everything the app can need, requested in one go on first launch.
     *
     * Three groups, and the grouping is why this is a single prompt sequence
     * rather than one dialog per feature:
     *
     * 1. Bluetooth — without it nothing works.
     * 2. Notification posting (Android 13+) — runtime permission for the
     *    connection foreground-service notice. Notification *listener access*
     *    for maps nav is a separate Settings toggle; Android cannot grant that
     *    through this dialog.
     * 3. Contacts, phone state, call log — caller ID only.
     *
     * Asking once, up front, is better than the alternative this replaces: a
     * rider granted Bluetooth, connected successfully, started a route, and saw
     * nothing on the cluster, with no indication that a permission was missing.
     */
    fun requestAllOnFirstRun() {
        val missing = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            missing += Manifest.permission.BLUETOOTH_SCAN
            missing += Manifest.permission.BLUETOOTH_CONNECT
        }
        // Location in both branches: Last Parked needs it, and the S+
        // branch previously skipped it entirely — the feature was dead on
        // every modern Android without any visible reason. (Background
        // location is a separate, later ask; foreground fix at disconnect
        // is what recordParkedIfPossible consumes.)
        missing += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            missing += Manifest.permission.POST_NOTIFICATIONS
        }
        // Caller ID. Denying these costs only the cluster's caller display, and
        // the navigation mirror works without them.
        missing += Manifest.permission.READ_PHONE_STATE
        missing += Manifest.permission.READ_CONTACTS
        missing += Manifest.permission.READ_CALL_LOG
        missing += Manifest.permission.ANSWER_PHONE_CALLS

        // Request CALL_PHONE only when it is declared (it is intentionally not:
        // Android restricts it to the default dialer). READ_PHONE_STATE,
        // READ_CONTACTS and READ_CALL_LOG are all runtime-grantable.

        val needed = missing.filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isEmpty()) {
            markFirstRunComplete()
            execute(afterFirstRun())
            return
        }
        Log.i(TAG, "first run: requesting ${needed.size} permissions")
        launcher.launch(needed.toTypedArray())
    }

    /** Ask for Bluetooth, then run [op]; runs it at once when already granted. */
    fun requestBle(op: PendingOp) {
        val missing = BlePermissions.required().filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            PermissionContinuation.consume(true) { execute(op) }
        } else {
            pendingOp = op
            launcher.launch(missing.toTypedArray())
        }
    }

    /**
     * Re-ask the caller-ID permissions when the rider turns call mirroring
     * on. They were previously requested only in the first-run batch, so
     * declining once burned them forever behind an ON switch. The result
     * reverts `mirrorPhoneCalls` when any of the three is declined.
     */
    fun requestCallerId() {
        val needed = listOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.ANSWER_PHONE_CALLS,
        ).filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            launcher.launch(needed.toTypedArray())
        }
    }

    fun saveState(outState: Bundle) {
        outState.putString(STATE_PENDING_OP, pendingOp?.let { PendingOp.encode(it) })
    }

    fun restoreState(savedInstanceState: Bundle?) {
        pendingOp = savedInstanceState?.getString(STATE_PENDING_OP)?.let { PendingOp.decode(it) }
    }

    private companion object {
        const val TAG = "MainActivity"
        const val PREFS = "tvsride"
        const val KEY_FIRST_RUN = "first_run_complete"
        const val STATE_PENDING_OP = "pending_op"
    }
}
