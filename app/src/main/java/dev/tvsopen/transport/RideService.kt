package dev.tvsopen.transport

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.tvsopen.session.ParkedInfo
import java.util.Locale
import dev.tvsopen.Nucleus
import dev.tvsopen.R
import dev.tvsopen.bikelog.BikeLogManager
import dev.tvsopen.log.Log
import dev.tvsopen.nav.MapsNotificationListener
import dev.tvsopen.nav.NavInstruction
import dev.tvsopen.nav.NavigationBridge
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.protocol.Command
import dev.tvsopen.protocol.FrameWriter
import dev.tvsopen.protocol.DashState
import dev.tvsopen.protocol.DecodedFrame
import dev.tvsopen.protocol.DriverRegistry
import dev.tvsopen.protocol.Field
import dev.tvsopen.protocol.FrameCodec
import dev.tvsopen.protocol.FrameInspector
import dev.tvsopen.protocol.NtorqDriver
import dev.tvsopen.protocol.ProtocolDriver
import dev.tvsopen.protocol.RoninU368Driver
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ClusterAlert
import dev.tvsopen.session.Session
import dev.tvsopen.trip.TelemetryTap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the BLE link and the HUD alive for as long as the session runs.
 *
 * A foreground service, because a ride outlasts any background execution
 * window and the cluster drops the link the moment the presence packet stops.
 */
class RideService : android.app.Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var bridge: NavigationBridge? = null
    /** Driver for the current link; needed outside connect() by the rider-name send. */
    private var driver: ProtocolDriver? = null
    /** Replays cluster media keys and call-switch presses on the phone. */
    private var mediaKeys: MediaKeys? = null
    private var callButtons: CallButtons? = null
    /**
     * Last call-switch value seen on 0x10 byte 12.
     *
     * The cluster repeats the switch inside a ~50 Hz stream, so acting on every
     * frame would answer and hang up twenty times in half a second. Only a
     * change from 0 to a command value is a press.
     */
    private var lastCallSwitch = 0
    /**
     * Held while connected, released on disconnect and on teardown.
     *
     * A foreground service alone does not keep the CPU awake: with the screen
     * off the coroutines driving the 2 s keepalive and 1.5 s nav control stall,
     * the cluster times out the HUD (the control frame is a liveness signal),
     * and then the link. The Doze exemption keeps the system from killing us;
     * this keeps us actually running. Partial, not full — the screen stays off.
     */
    @Volatile private var linkWakeLock: PowerManager.WakeLock? = null

    /** True after a CONNECTED state, so a disconnect records where the scooter was left. */
    private var hadLiveLink = false

    /** What the link state machine asks of this service; each line is what used to run inline. */
    @Suppress("TooManyFunctions") // implements LinkHost, one method per side effect
    private val host = object : LinkHost {
        override fun enterForeground() { this@RideService.enterForeground() }
        override fun rememberConnection(address: String, model: VehicleModel) {
            RidePrefs.load(this@RideService).updateLastConnection(address, model.name)
        }
        override fun publish(state: ConnectionState, model: VehicleModel, address: String?) {
            Session.onConnection(state, model, address)
            BikeLogManager.shared(this@RideService).onConnectionChanged(state, model, address)
        }
        override fun publishedState(): ConnectionState = Session.connection.value.state
        override fun notify(text: String) { this@RideService.notify(text) }
        override fun stopBridgeLoops() {
            bridge?.stopKeepalive()
            bridge?.stopNavigation()
        }
        override fun releaseWakeLock() { this@RideService.releaseWakeLock() }
        override fun prepareLink(transport: ClusterTransport, model: VehicleModel): LinkSession =
            this@RideService.prepareLink(transport, model)
        override fun recordParked() { recordParkedIfPossible() }
        override fun forgetDriver() { driver = null }
        override fun forgetBridge() { bridge = null }
    }

    /**
     * The link state machine: connect requests, unexpected-drop recovery,
     * deliberate disconnect. Its retries and switch run on [scope], as they
     * always did, so `scope.cancel()` in [onDestroy] still stops them.
     */
    private val link = LinkController(
        newTransport = { ScooterBleService(applicationContext) },
        scheduler = CoroutineLinkScheduler(scope),
        host = host,
    )

    private fun holdWakeLock() {
        if (linkWakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        linkWakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "TVSRide:link",
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
        Log.i(TAG, "wake lock held for link lifetime")
    }

    private fun releaseWakeLock() {
        runCatching { if (linkWakeLock?.isHeld == true) linkWakeLock?.release() }
        linkWakeLock = null
    }

    override fun onCreate() {
        super.onCreate()
        // The log file sink and the ride log are attached in TvsApp.onCreate,
        // which has always run by the time any component is created.
        val appVersion = runCatching {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrDefault("unknown")
        Log.i(TAG, "service created (sdk ${Build.VERSION.SDK_INT}, " +
            "app $appVersion)")
        // Caller ID for calls whose dialer posts no notification.
        phoneState.start()

        // A `connectedDevice` foreground service needs BLUETOOTH_CONNECT or
        // BLUETOOTH_SCAN to be *granted*, not merely declared. Starting it
        // before the permission dialog is answered throws SecurityException
        // here, so degrade instead of throwing.
        //
        // Note this catch only covers the synchronous SecurityException. A
        // rejected *notification* is reported asynchronously by the system as a
        // RemoteServiceException and cannot be caught here — that is why
        // `buildNotification` creates the channel itself.
        try {
            startForegroundTyped("Starting…")
        } catch (e: SecurityException) {
            // Not necessarily Bluetooth. On Android 14+ a location-typed
            // startForeground from the background (the boot receiver) is
            // refused without background-location eligibility even when
            // while-in-use location is granted — observed 2026-12-13 via
            // MY_PACKAGE_REPLACED: the typed start was refused, the old
            // log blamed BLUETOOTH_CONNECT, stopSelf ran, and the boot
            // resume died before connecting. Retry connectedDevice-only
            // (the link is the point of the service); connect() re-tries
            // the widened type via enterForeground() once foregrounded.
            Log.w(TAG, "typed startForeground refused: ${e.message}; " +
                "retrying connectedDevice only")
            try {
                startForegroundConnectedDeviceOnly("Starting…")
            } catch (e2: SecurityException) {
                Log.e(TAG, "cannot enter foreground: ${e2.message}; stopping rather than idling")
                // Stopping is the point. If we keep running after a refused
                // startForeground, Android kills the whole app ~10s later with
                // ForegroundServiceDidNotStartInTimeException — a crash that
                // blames whichever Compose handler happened to start the
                // service, rather than the missing permission. MainActivity
                // checks first, so reaching this means we were started some
                // other way.
                stopSelf()
                return
            }
        }
    }

    /**
     * Enter foreground with the `location` type included only when a
     * location permission is actually granted.
     *
     * The in-app navigation engine consumes GPS updates with the screen
     * off; on Android 14+ a `connectedDevice`-only foreground service gets
     * no background location delivery, so the HUD froze at its last
     * instruction while the rider kept moving. Declaring the type
     * unconditionally would crash `startForeground` for riders who denied
     * location, hence the runtime check (the manifest declares both types;
     * the call passes a subset).
     */
    private fun startForegroundTyped(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val locGranted =
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
            val type = if (locGranted) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            startForeground(NOTIF_ID, notification, type)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    /** connectedDevice-only entry: fallback when the location type is refused. */
    private fun startForegroundConnectedDeviceOnly(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    /** Called once the activity has the runtime BLE permissions. */
    private fun enterForeground() {
        runCatching { startForegroundTyped("Connecting…") }
            .onFailure { Log.w(TAG, "foreground still refused: ${it.message}") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                val address = intent.getStringExtra(EXTRA_ADDRESS)
                if (address.isNullOrBlank()) {
                    Log.w(TAG, "connect requested without an address; ignoring")
                } else {
                    val model = vehicleModelOrNull(intent.getStringExtra(EXTRA_MODEL))
                        ?: VehicleModel.DEFAULT_MODEL
                    link.connect(address, model)
                }
            }
            ACTION_FIND_MY -> bridge?.setFindMyScooter(true)
            ACTION_STOP_FIND_MY -> bridge?.setFindMyScooter(false)
            ACTION_START_NAV -> bridge?.startNavigation()
            ACTION_STOP_NAV -> bridge?.stopNavigation()
            ACTION_UPDATE_RIDER_NAME -> sendRiderNameIfConnected()
            ACTION_DISCONNECT -> {
                link.teardown()
                stopSelf()
                return START_NOT_STICKY
            }
            // START_STICKY delivers a null intent after the process is killed.
            // Falling through leaves the service alive and foregrounded with no
            // link, which looks connected on the dash and never recovers. Re-open
            // the last known cluster instead; harmless when there is none.
            null -> resumeLastConnection()
            else -> Log.w(TAG, "unknown action ${intent?.action}; ignoring")
        }
        return START_STICKY
    }

    /**
     * Re-open the last link, if one is remembered and ride mode is still on.
     *
     * This is what makes `START_STICKY` and `RECEIVE_BOOT_COMPLETED` mean
     * something: both start this service without an address, and without this
     * the app would come back to life doing nothing.
     */
    private fun resumeLastConnection() {
        val prefs = RidePrefs.load(this)
        val address = prefs.lastAddress
        if (address.isNullOrBlank()) {
            Log.i(TAG, "sticky restart with no remembered cluster; idling")
            return
        }
        if (!prefs.resumeOnBoot && link.transport?.let { it.state.value == ConnectionState.CONNECTED } != true) {
            // Only resume automatically when the user opted in; otherwise stay
            // idle rather than silently reattaching to their scooter.
            Log.i(TAG, "sticky restart; not resuming (resume-on-boot is off)")
            return
        }
        val model = vehicleModelOrNull(prefs.lastModelId)
            ?: VehicleModel.DEFAULT_MODEL
        Log.i(TAG, "sticky restart; resuming $address")
        link.connect(address, model)
    }

    /**
     * The service side of one link, built by [link] just before it asks the
     * transport to connect: the driver, the nav bridge and their collectors.
     */
    private fun prepareLink(transport: ClusterTransport, model: VehicleModel): LinkSession {
        // Driven by `sharesNtorqProtocol()`, not by listing models here. This
        // used to special-case `VehicleModel.NTORQ` and defer everything else to
        // the registry, which is a second list that has to agree with the one
        // `Nucleus` registers from — and it silently did not when the Ntorq 125
        // Race was added, because a miss here means the generic profile and a
        // dashboard full of `—` rather than an error. One source of truth.
        val prefs = RidePrefs.load(this)
        val driver = when {
            model.sharesNtorqProtocol() -> NtorqDriver(model)
            model == VehicleModel.RONIN_U368 -> RoninU368Driver.withKeepalive { prefs.roninKeepalive }
            else -> DriverRegistry.forModel(model)
        }
        transport.codec = if (model == VehicleModel.RONIN_U368) {
            FrameCodec.roninU368(allowWrites = prefs.roninKeepalive)
        } else {
            model.frameCodec()
        }
        if (transport.codec != FrameCodec.Plain) {
            Log.i(TAG, "frames for ${model.displayName} are unscrambled in the transport")
        }
        val b = NavigationBridge(transport, scope, driver)
        bridge = b
        this.driver = driver
        mediaKeys = mediaKeys ?: MediaKeys(applicationContext)
        callButtons = callButtons ?: CallButtons(applicationContext)
        lastCallSwitch = 0
        return RideLink(transport, model, driver, b)
    }

    /** One link's collectors and its CONNECTED / DISCONNECTED effects, bound to its own bridge. */
    private inner class RideLink(
        private val transport: ClusterTransport,
        private val model: VehicleModel,
        private val driver: ProtocolDriver,
        private val b: NavigationBridge,
    ) : LinkSession {
        private val drv = driver

        override fun start(onState: suspend (ConnectionState) -> Unit): LinkTask = JobTask(
            scope.launch {
                // The link owns a wake lock while connected; without it the
                // keepalive and nav loops stall the moment the screen goes off.
                // Held on CONNECTED and released on DISCONNECTED rather than for
                // the whole job: after a drop the collectors stay alive waiting
                // for a reconnect, and holding a lock through that idle wait would
                // drain the battery for nothing.
                // One for the bridge (nav state)…
                //
                // Driven by `Session.hud`, not by BLE frames. It used to be a
                // `transport.frames.collect` that re-read the instruction on every
                // frame through `MapsNotificationListenerRef` — and that ref was
                // never assigned anywhere, so the bridge was handed `null` every
                // time. Navigation mirroring therefore sent **nothing at all**, and
                // looked fine because the UI strip reads `Session.hud` itself and
                // never went through the bridge. Sampling navigation on the BLE
                // clock was wrong twice over: it couples two unrelated rates, and it
                // means a nav step waits for the next frame to be forwarded.
                launch {
                    Session.hud.collect { hud ->
                        b.onInstruction(
                            NavInstruction(
                                title = hud.instructionTitle.orEmpty(),
                                street = hud.street.orEmpty(),
                                distanceMeters = hud.distanceMeters,
                                etaMinutes = hud.etaMinutes,
                                pictogram = hud.pictogramId,
                                provider = hud.provider.orEmpty(),
                            ).takeIf { hud.active },
                        )
                    }
                }
                launch {
                    transport.stageEvents.collect { ev ->
                        Session.onGattStage(ev.stage, ev.detail)
                        BikeLogManager.shared(this@RideService).onGattStage(
                            SystemClock.elapsedRealtimeNanos(),
                            System.currentTimeMillis(),
                            ev.stage,
                            ev.detail,
                        )
                    }
                }
                if (model == VehicleModel.RONIN_U368) {
                    launch {
                        RidePrefs.load(this@RideService).roninKeepaliveFlow.collect { allow ->
                            transport.codec = FrameCodec.roninU368(allowWrites = allow)
                            if (allow && transport.state.value == ConnectionState.CONNECTED) {
                                Log.i(TAG, "Ronin 5B 4A keepalive enabled (opt-in)")
                                b.startKeepalive(::currentDashState)
                            } else if (!allow) {
                                b.stopKeepalive()
                            }
                        }
                    }
                }
                // …one decoding telemetry into the UI session, answering the
                // cluster's handshake when it challenges…
                launch {
                    transport.frames.collect { frame ->
                        if (frame.direction != BleFrame.Direction.INBOUND) return@collect
                        val response = driver.buildChallengeResponse(frame.bytes)
                        val bikeLogs = BikeLogManager.shared(this@RideService)
                        if (response != null) {
                            bikeLogs.onChallengeFrame(frame.atElapsedNanos, frame.atMillis, frame.bytes)
                            Log.i(TAG, "answering cluster challenge")
                            transport.write(response)
                        } else {
                            val decoded = driver.decode(frame.bytes)
                            if (decoded != null) {
                                Session.onFrameAccepted(decoded.dataId, frame.bytes.contentHashCode(), frame.atMillis)
                                bikeLogs.onAcceptedFrame(frame.atElapsedNanos, frame.atMillis, frame.bytes, decoded)
                                // Accepted frames only, stamped at receipt, for
                                // a running trip recording (no-op otherwise).
                                TelemetryTap.onFrame(frame.atElapsedNanos, frame.bytes)
                                Session.onFrame(decoded)
                                handleClusterButton(driver, decoded)
                            } else {
                                val rejection = FrameInspector.inspectRejected(driver, frame.bytes)
                                Session.onFrameRejected(rejection, frame.atMillis)
                                bikeLogs.onRejectedFrame(frame.atElapsedNanos, frame.atMillis, frame.bytes, rejection)
                            }
                        }
                    }
                }
                // …and one following the link state; [link] publishes it to the
                // Session, logs it, and calls back into onConnected /
                // onDisconnected below. The bridge keeps its own HUD counters,
                // so frames-sent and errors are mirrored into the Session the UI
                // actually reads — otherwise "Hud frames sent" stays 0 forever
                // while the bridge counts privately.
                launch {
                    transport.state.collect { st ->
                        if (st != ConnectionState.CONNECTING) {
                            TelemetryTap.onLink(
                                SystemClock.elapsedRealtimeNanos(),
                                st == ConnectionState.CONNECTED,
                            )
                        }
                        onState(st)
                    }
                }
                launch {
                    var lastAlert: ClusterAlert? = null
                    Session.alert.collect { alert ->
                        val t = link.transport ?: return@collect
                        if (t.state.value != ConnectionState.CONNECTED) {
                            lastAlert = alert
                            return@collect
                        }
                        if (alert != null) {
                            sendAlert(drv, t, alert)
                        } else if (lastAlert?.kind == ClusterAlert.Kind.CALL) {
                            sendCallEnded(drv, t)
                        } else if (lastAlert?.kind == ClusterAlert.Kind.MESSAGE) {
                            clearSocialCounts(drv, t)
                        }
                        lastAlert = alert
                    }
                }
                launch {
                    var wasPlaying = false
                    Session.music.collect { music ->
                        val t = link.transport ?: return@collect
                        if (t.state.value != ConnectionState.CONNECTED) return@collect
                        if (music == null && !wasPlaying) return@collect
                        val frames = drv.buildMusic(music)
                        if (frames.isEmpty()) return@collect
                        wasPlaying = music != null
                        Log.i(TAG, if (music == null) "cluster music stopped" else "cluster music: mirrored")
                        frames.forEach { t.write(it) }
                    }
                }
                launch {
                    b.hud.collect { h ->
                        Session.onHud { it.copy(framesSent = h.framesSent, lastError = h.lastError) }
                    }
                }
            },
        )

        override suspend fun onConnected() {
            hadLiveLink = true
            notify("Connected to ${model.displayName}")
            holdWakeLock()
            if (model == VehicleModel.RONIN_U368) {
                transport.codec = FrameCodec.roninU368(allowWrites = RidePrefs.load(this@RideService).roninKeepalive)
            }
            if (!transport.codec.supportsWrites) return
            // Auto-start here, not only from the activity's
            // LaunchedEffect: if the UI process dies while the
            // screen is off, nothing else sends START_NAV and
            // the mirror silently stays down. startNavigation
            // early-returns when already running, and the
            // toggle's explicit STOP_NAV still wins — the next
            // onInstruction(null) clears it.
            if (driver.capabilities.navigationHud && RidePrefs.load(this@RideService).navigationMirroring) {
                b.startNavigation()
                // Turns posted while the link was down were
                // ignored. Replay the live notification now so
                // the cluster resumes on the current step even
                // if the maps app stays quiet afterwards.
                MapsNotificationListener.replayActiveOnConnect()
            }
            // Greeting first, like the official sendInitialData:
            // the cluster shows it on ignition, and a name saved
            // while disconnected goes out on the next connect.
            sendRiderNameIfConnected()
            // An alert that arrived while disconnected was
            // recorded by the alert collector but never sent:
            // StateFlow will not re-fire for the same value
            // on reconnect, so replay the current one here.
            link.transport?.let { t ->
                Session.alert.value?.let { alert -> sendAlert(drv, t, alert) }
            }
            if (driver.capabilities.keepalive) {
                b.startKeepalive(::currentDashState)
            }
        }

        override fun onDisconnected() {
            releaseWakeLock()
            // Stop the bridge loops with the link: they run on
            // the service scope, not linkJob, so without this
            // they keep firing no-op writes (and hold the
            // stale instruction) until a later connect.
            b.stopKeepalive()
            b.stopNavigation()
            recordParkedIfPossible()
            notify("Disconnected")
        }
    }

    /** Coarse phone battery as 0-5 bars, for the cluster ping packet. */
    private fun batteryBars(): Int {
        val pct = android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY
        val level = getSystemService(android.os.BatteryManager::class.java)
            ?.getIntProperty(pct) ?: -1
        return PhoneStatus.batteryBars(level)
    }

    private fun currentDashState() = DashState(
        timeMillis = System.currentTimeMillis(),
        batteryBars = batteryBars(),
        signalBars = PhoneStatus.SIGNAL_BARS,
        is24Hour = DateFormat.is24HourFormat(this),
    )

    /**
     * Send the saved rider name when there is a live link, else just remember it.
     *
     * A blank name is not "send an empty greeting" — the cluster shows
     * `HELLO RIDER` in that state, so there is nothing to write. A save made
     * while disconnected goes out on the next connect instead, which is why
     * this never warns: no link is the normal case, not a fault.
     */
    private fun sendRiderNameIfConnected() {
        val name = RidePrefs.load(this).riderName
        val transport = link.transport
        val drv = driver
        if (name.isNullOrBlank() || transport == null || drv == null) return
        if (transport.state.value != ConnectionState.CONNECTED) {
            Log.i(TAG, "rider name saved; will send on next connection")
            return
        }
        val frame = drv.buildRiderName(name) ?: return
        scope.launch {
            // A failed write was silent here, so a missing greeting left no trace.
            if (transport.write(frame)) {
                Log.i(TAG, "rider name sent (${name.length} chars)")
            } else {
                Log.w(TAG, "rider name not sent; link not ready")
            }
        }
    }

    private suspend fun sendAlert(
        driver: ProtocolDriver,
        transport: FrameWriter,
        alert: ClusterAlert,
    ) {
        // Clusters that show counts, not text (the Ntorq 150 TFT).
        if (alert.kind == ClusterAlert.Kind.MESSAGE && driver.buildSocialCounts(0, 0, 0, 0) != null) {
            social.add(alert)
            Log.i(TAG, "cluster message alert: counts ${social.summary()}")
            social.frame(driver)?.let { transport.write(it) }
            return
        }
        val plan = AlertFrames.plan(driver, alert)
        plan.logLine?.let { Log.i(TAG, it) }
        plan.frames.forEach { transport.write(it) }
    }

    private val phoneState by lazy { PhoneStateWatcher(this) }

    /** Unread counts for clusters that show them; see [SocialCounts]. */
    private val social = SocialCounts()

    private suspend fun clearSocialCounts(driver: ProtocolDriver, transport: FrameWriter) {
        if (social.isEmpty()) return
        social.clear()
        Log.i(TAG, "cluster message counts cleared")
        social.frame(driver)?.let { transport.write(it) }
    }

    private suspend fun sendCallEnded(driver: ProtocolDriver, transport: FrameWriter) {
        // Best-effort clear: send an idle/ended caller frame where the driver
        // supports it. The cluster typically times the display out on its own.
        val frame = driver.buildCallerInfo("", null, Command.CALL_IDLE)
        if (frame != null) {
            Log.i(TAG, "cluster call alert cleared")
            transport.write(frame)
        }
    }

    private fun recordParkedIfPossible() {
        if (!hadLiveLink) return
        hadLiveLink = false
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            Log.i(TAG, "parked spot not recorded: no location permission")
            return
        }
        val lm = getSystemService(LocationManager::class.java) ?: return
        val loc = bestLastLocation(lm) ?: run {
            Log.i(TAG, "parked spot not recorded: no recent location fix")
            return
        }
        val label = String.format(Locale.US, "%.5f, %.5f", loc.latitude, loc.longitude)
        val info = ParkedInfo(System.currentTimeMillis(), label, null)
        RidePrefs.load(this).saveParked(info.atMillis, info.label)
        Session.onParked(info)
        // Coordinates are exact home/work locations; keep them in prefs/UI only.
        Log.i(TAG, "parked spot saved")
    }

    @SuppressLint("MissingPermission")
    private fun bestLastLocation(lm: LocationManager): Location? {
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        )
        return providers.asSequence()
            .mapNotNull { provider ->
                runCatching {
                val enabled = provider == LocationManager.PASSIVE_PROVIDER || lm.isProviderEnabled(provider)
                if (enabled) lm.getLastKnownLocation(provider) else null
                }.getOrNull()
            }
            .filter { ParkedLocationPolicy.isRecent(it.time, System.currentTimeMillis()) }
            .maxByOrNull { it.time }
    }

    /**
     * Act on the two inbound channels the cluster uses as a remote control.
     *
     * `0x6B` carries media commands on both families (`0x54` is the ACK/doc
     * channel, not a command). `0x10` byte 12 carries the call switch on the
     * Jupiter; on the Ntorq the same offset is transcribed as a location tag,
     * so the call path is gated on the driver's capability rather than on the
     * id alone.
     */
    private fun handleClusterButton(driver: ProtocolDriver, frame: DecodedFrame) {
        if (frame.dataId == ClusterInput.MEDIA_DATA_ID && driver.capabilities.musicKeys) {
            val cmd = frame.field(Field.MUSIC_COMMAND)?.toInt() ?: return
            mediaKeys?.handle(cmd)
            return
        }
        if (frame.dataId == ClusterInput.CALL_SWITCH_DATA_ID && driver.capabilities.callButtons) {
            val sw = frame.field(Field.SWITCH_STATUS)?.toInt() ?: ClusterInput.CALL_SWITCH_IDLE
            // Edge-trigger: the stream repeats the same value for tens of
            // frames, so act only on the transition into a command.
            ClusterInput.callSwitchPress(lastCallSwitch, sw)?.let { callButtons?.handle(it) }
            lastCallSwitch = sw
        }
    }

    override fun onDestroy() {
        phoneState.stop()
        link.teardown()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    /**
     * Create the channel if it is missing.
     *
     * This has to be callable from `buildNotification`, not just from `notify`.
     * `startForeground` posts to the channel too, and posting to a channel that
     * does not exist yet fails as
     * `CannotPostForegroundServiceNotificationException: Bad notification for
     * startForeground` — an exception the *system* posts back to the app's main
     * thread, so the `try`/`catch` around `startForeground` cannot catch it and
     * the process dies. That is exactly what happened: the channel was only
     * created as a side effect of `notify`, which nothing reached because no
     * connection had ever completed, so the first `startForeground` in
     * `onCreate` always faced a channel that had never been created.
     */
    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Ride", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun notify(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        // Before the builder, not after: an FGS notification is a real post.
        ensureChannel()
        val pending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, dev.tvsopen.ui.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("TVSRide")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "RideService"
        const val CHANNEL = "ride"
        const val NOTIF_ID = 1
        const val ACTION_CONNECT = "dev.tvsopen.CONNECT"
        const val ACTION_FIND_MY = "dev.tvsopen.FIND_MY"
        const val ACTION_STOP_FIND_MY = "dev.tvsopen.STOP_FIND_MY"
        const val ACTION_START_NAV = "dev.tvsopen.START_NAV"
        const val ACTION_STOP_NAV = "dev.tvsopen.STOP_NAV"
        const val ACTION_UPDATE_RIDER_NAME = "dev.tvsopen.UPDATE_RIDER_NAME"
        const val ACTION_DISCONNECT = "dev.tvsopen.DISCONNECT"

        const val EXTRA_ADDRESS = "address"
        const val EXTRA_MODEL = "model"

        /**
         * The intent that asks this service to connect to [address] as [model]
         * (a [VehicleModel] enum name). Each caller decides its own model
         * fallback; an unparseable name ends as the default model in
         * [onStartCommand].
         */
        fun connectIntent(context: Context, address: String, model: String): Intent =
            Intent(context, RideService::class.java)
                .setAction(ACTION_CONNECT)
                .putExtra(EXTRA_ADDRESS, address)
                .putExtra(EXTRA_MODEL, model)
    }
}
