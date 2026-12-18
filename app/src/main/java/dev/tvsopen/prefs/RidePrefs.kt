// Small persisted settings that outlive the process.
//
// Separate from ui.theme.ThemePrefs because these affect behaviour rather than
// appearance, and the ride state in particular is read by a BroadcastReceiver
// that runs with no UI and no Activity.

package dev.tvsopen.prefs

import android.content.Context
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide settings store over one SharedPreferences file.
 *
 * [load] returns a single cached instance, so every caller (activity, service,
 * receivers, notification listener) sees the same in-memory values. Settings
 * the UI watches are additionally exposed as `StateFlow`s, seeded from disk at
 * construction; every write goes through a setter here, which updates the flow
 * and persists with `apply()` in the same call. Nothing else writes these keys,
 * so the flow and the file cannot drift apart.
 */
class RidePrefs private constructor(private val ctx: Context) {

    private val sp = ctx.applicationContext
        .getSharedPreferences(NAME, Context.MODE_PRIVATE)

    private val _rideMode = MutableStateFlow(sp.getBoolean(KEY_RIDE_MODE, false))

    /** Persisted ride-mode flag; the UI observes `Session.rideMode` instead. */
    val rideMode: Boolean
        get() = _rideMode.value

    private val _resumeOnBoot = MutableStateFlow(sp.getBoolean(KEY_RESUME_BOOT, false))

    /** True when the user opted into reconnecting after a reboot. */
    val resumeOnBoot: Boolean
        get() = _resumeOnBoot.value

    val resumeOnBootFlow: StateFlow<Boolean> = _resumeOnBoot.asStateFlow()

    /**
     * Named `updateX` rather than a property setter: these values were once
     * Compose-state delegates with a `private set`, and the existing call
     * sites keep their spelling.
     */
    fun updateRideMode(on: Boolean) {
        _rideMode.value = on
        sp.edit().putBoolean(KEY_RIDE_MODE, on).apply()
    }

    fun updateResumeOnBoot(on: Boolean) {
        _resumeOnBoot.value = on
        sp.edit().putBoolean(KEY_RESUME_BOOT, on).apply()
    }

    /**
     * Last link the service established, for reconnect-after-reboot. Plain
     * getters, not observable state: only MainActivity reads them once at
     * startup, and SharedPreferences is the source of truth.
     */
    val lastAddress: String?
        get() = sp.getString(KEY_LAST_ADDRESS, null)

    val lastModelId: String?
        get() = sp.getString(KEY_LAST_MODEL, null)

    fun updateLastConnection(address: String, modelId: String) {
        sp.edit()
            .putString(KEY_LAST_ADDRESS, address)
            .putString(KEY_LAST_MODEL, modelId)
            .apply()
    }

    /** Explicit user's selection from the scan row; survives later rediscovery. */
    fun updateSelectedModel(address: String, modelId: String) {
        sp.edit().putString(modelKey(address), modelId).apply()
    }

    fun selectedModel(address: String): String? = sp.getString(modelKey(address), null)

    /** Scan preference; default is unfiltered because the Ntorq advertises no UUID. */
    var onlySmartXonnect: Boolean
        get() = sp.getBoolean(KEY_ONLY_SMART_XONNECT, false)
        set(value) { sp.edit().putBoolean(KEY_ONLY_SMART_XONNECT, value).apply() }

    private val _navigationMirroring =
        MutableStateFlow(sp.getBoolean(KEY_NAVIGATION_MIRRORING, true))

    /** Navigation mirroring is the product default; preserve an explicit opt-out. */
    var navigationMirroring: Boolean
        get() = _navigationMirroring.value
        set(value) {
            _navigationMirroring.value = value
            sp.edit().putBoolean(KEY_NAVIGATION_MIRRORING, value).apply()
        }

    val navigationMirroringFlow: StateFlow<Boolean> = _navigationMirroring.asStateFlow()

    private val _mirrorPhoneCalls = MutableStateFlow(sp.getBoolean(KEY_MIRROR_PHONE_CALLS, true))

    /**
     * Mirror incoming phone calls to the cluster (caller name/number).
     *
     * Observable because it has a second writer besides its switch: the
     * permission result reverts it when a caller-ID permission is declined.
     */
    var mirrorPhoneCalls: Boolean
        get() = _mirrorPhoneCalls.value
        set(value) {
            _mirrorPhoneCalls.value = value
            sp.edit().putBoolean(KEY_MIRROR_PHONE_CALLS, value).apply()
        }

    val mirrorPhoneCallsFlow: StateFlow<Boolean> = _mirrorPhoneCalls.asStateFlow()

    /** Extra maps packages the rider added in More, beyond the built-in list. */
    var extraMapsPackages: Set<String>
        get() = sp.getStringSet(KEY_EXTRA_MAPS_PACKAGES, emptySet()) ?: emptySet()
        set(value) { sp.edit().putStringSet(KEY_EXTRA_MAPS_PACKAGES, value).apply() }

    /** Apps whose notifications are mirrored as messages, in addition to the built-in list. */
    var extraMessagePackages: Set<String>
        get() = sp.getStringSet(KEY_EXTRA_MESSAGE_PACKAGES, emptySet()) ?: emptySet()
        set(value) { sp.edit().putStringSet(KEY_EXTRA_MESSAGE_PACKAGES, value).apply() }

    /** Apps whose call notifications are mirrored, in addition to the built-in list. */
    var extraCallPackages: Set<String>
        get() = sp.getStringSet(KEY_EXTRA_CALL_PACKAGES, emptySet()) ?: emptySet()
        set(value) { sp.edit().putStringSet(KEY_EXTRA_CALL_PACKAGES, value).apply() }

    /** Mirror any app's notifications, not just known maps/message/call apps. */
    var mirrorAnyAppNotifications: Boolean
        get() = sp.getBoolean(KEY_MIRROR_ANY_APP_NOTIFICATIONS, false)
        set(value) { sp.edit().putBoolean(KEY_MIRROR_ANY_APP_NOTIFICATIONS, value).apply() }

    /** Opt-in: put SMS body text on the cluster instead of sender/count only. */
    var mirrorMessageText: Boolean
        get() = sp.getBoolean(KEY_MIRROR_MESSAGE_TEXT, false)
        set(value) { sp.edit().putBoolean(KEY_MIRROR_MESSAGE_TEXT, value).apply() }

    /** Opt-in: add call type (missed/outgoing) to the caller line. */
    var mirrorCallDetails: Boolean
        get() = sp.getBoolean(KEY_MIRROR_CALL_DETAILS, false)
        set(value) { sp.edit().putBoolean(KEY_MIRROR_CALL_DETAILS, value).apply() }

    private val _homeCardsOverride = MutableStateFlow(
        if (sp.contains(KEY_HOME_CARDS)) {
            sp.getStringSet(KEY_HOME_CARDS, emptySet())?.toSet() ?: emptySet()
        } else {
            null
        },
    )

    /** User override for Home cards; null means use the model defaults. */
    var homeCardsOverride: Set<String>?
        get() = _homeCardsOverride.value
        set(value) {
            // A copy: the set handed to putStringSet must not be mutated
            // later, and the flow must not share an instance with the caller.
            val stored = value?.toSet()
            _homeCardsOverride.value = stored
            sp.edit().apply {
                if (stored == null) remove(KEY_HOME_CARDS)
                else putStringSet(KEY_HOME_CARDS, stored)
            }.apply()
        }

    val homeCardsOverrideFlow: StateFlow<Set<String>?> = _homeCardsOverride.asStateFlow()

    private val _autoConnect = MutableStateFlow(sp.getBoolean(KEY_AUTO_CONNECT, false))

    /** Opt-in: connect when Android sees the associated vehicle in range. */
    var autoConnect: Boolean
        get() = _autoConnect.value
        set(value) {
            _autoConnect.value = value
            sp.edit().putBoolean(KEY_AUTO_CONNECT, value).apply()
        }

    val autoConnectFlow: StateFlow<Boolean> = _autoConnect.asStateFlow()

    /** Address currently watched through CompanionDeviceManager. */
    var observedCompanion: String?
        get() = sp.getString(KEY_OBSERVED_COMPANION, null)
        set(value) { sp.edit().putString(KEY_OBSERVED_COMPANION, value).apply() }

    /** Addresses for which the system association dialog was already shown. */
    var companionAsked: Set<String>
        get() = sp.getStringSet(KEY_COMPANION_ASKED, emptySet()) ?: emptySet()
        set(value) { sp.edit().putStringSet(KEY_COMPANION_ASKED, value).apply() }

    private val _keepScreenOn = MutableStateFlow(sp.getBoolean(KEY_KEEP_SCREEN_ON, false))

    /** Keep the screen awake while the app is open — for testing only. */
    val keepScreenOn: Boolean
        get() = _keepScreenOn.value

    val keepScreenOnFlow: StateFlow<Boolean> = _keepScreenOn.asStateFlow()

    fun updateKeepScreenOn(on: Boolean) {
        _keepScreenOn.value = on
        sp.edit().putBoolean(KEY_KEEP_SCREEN_ON, on).apply()
    }

    private val _roninKeepalive = MutableStateFlow(sp.getBoolean(KEY_RONIN_KEEPALIVE, false))

    /** Opt-in: send `5B 4A` phone-status keepalive on Ronin 225 to wake full telemetry. */
    var roninKeepalive: Boolean
        get() = _roninKeepalive.value
        set(value) {
            _roninKeepalive.value = value
            sp.edit().putBoolean(KEY_RONIN_KEEPALIVE, value).apply()
        }

    val roninKeepaliveFlow: StateFlow<Boolean> = _roninKeepalive.asStateFlow()

    /** Mirror message/app notifications (sender and count, never the message text). */
    var mirrorMessages: Boolean
        get() = sp.getBoolean(KEY_MIRROR_MESSAGES, false)
        set(value) { sp.edit().putBoolean(KEY_MIRROR_MESSAGES, value).apply() }

    private val _riderName = MutableStateFlow(sp.getString(KEY_RIDER_NAME, null))

    /** Local profile name, sent to the cluster as its greeting. */
    val riderName: String?
        get() = _riderName.value

    /** Observable so the More footer updates on save/clear. */
    val riderNameFlow: StateFlow<String?> = _riderName.asStateFlow()

    fun updateRiderName(value: String?) {
        val trimmed = value?.trim()?.takeIf { it.isNotEmpty() }
        _riderName.value = trimmed
        sp.edit().apply {
            if (trimmed == null) remove(KEY_RIDER_NAME) else putString(KEY_RIDER_NAME, trimmed)
        }.apply()
    }

    private val _findMyEnabled = MutableStateFlow(sp.getBoolean(KEY_FIND_MY_ENABLED, false))

    /**
     * Find-my-scooter toggle, persisted so the UI can re-sync it on every
     * CONNECTED (a toggle made while disconnected must not vanish). The
     * service does not read it: each connect builds a fresh bridge with
     * find-my off, and the activity replays this value onto it.
     */
    val findMyEnabled: Boolean
        get() = _findMyEnabled.value

    val findMyEnabledFlow: StateFlow<Boolean> = _findMyEnabled.asStateFlow()

    fun updateFindMyEnabled(on: Boolean) {
        _findMyEnabled.value = on
        sp.edit().putBoolean(KEY_FIND_MY_ENABLED, on).apply()
    }

    /**
     * Recent in-app-navigation destinations, most recent first, encoded as
     * `label|lat,lon` lines (max 5). Plain strings: read once per screen.
     */
    var recentDestinations: List<String>
        get() = sp.getString(KEY_RECENT_DESTINATIONS, "")
            ?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        set(value) {
            sp.edit().putString(KEY_RECENT_DESTINATIONS, value.take(5).joinToString("\n")).apply()
        }

    fun addRecentDestination(entry: String) {
        recentDestinations = (listOf(entry) + recentDestinations).distinct().take(5)
    }

    /** Last known parked spot, recorded locally when the link drops. */
    var parkedAtMillis: Long
        get() = sp.getLong(KEY_PARKED_AT, 0L)
        private set(value) { sp.edit().putLong(KEY_PARKED_AT, value).apply() }

    var parkedLabel: String?
        get() = sp.getString(KEY_PARKED_LABEL, null)
        private set(value) { sp.edit().putString(KEY_PARKED_LABEL, value).apply() }

    fun saveParked(atMillis: Long, label: String?) {
        sp.edit()
            .putLong(KEY_PARKED_AT, atMillis)
            .putString(KEY_PARKED_LABEL, label)
            .apply()
    }

    private val _tripVideoQuality = MutableStateFlow(
        sp.getString(KEY_TRIP_VIDEO_QUALITY, DEFAULT_TRIP_QUALITY) ?: DEFAULT_TRIP_QUALITY,
    )

    /** Selected video quality ID for Trip Record (`480p`, `720p`, `1080p`, `2160p`). */
    var tripVideoQuality: String
        get() = _tripVideoQuality.value
        set(value) {
            _tripVideoQuality.value = value
            sp.edit().putString(KEY_TRIP_VIDEO_QUALITY, value).apply()
        }

    val tripVideoQualityFlow: StateFlow<String> = _tripVideoQuality.asStateFlow()

    private val _tripFrameRate = MutableStateFlow(sp.getInt(KEY_TRIP_FRAME_RATE, DEFAULT_TRIP_FPS))

    /** Selected target frame rate for Trip Record (`24`, `30`, `60`). */
    var tripFrameRate: Int
        get() = _tripFrameRate.value
        set(value) {
            _tripFrameRate.value = value
            sp.edit().putInt(KEY_TRIP_FRAME_RATE, value).apply()
        }

    val tripFrameRateFlow: StateFlow<Int> = _tripFrameRate.asStateFlow()

    private val _autoLogBikes = MutableStateFlow(
        sp.getStringSet(KEY_AUTO_LOG_BIKES, emptySet())
            .orEmpty()
            .mapNotNull(::normalizeBikeAddress)
            .toSet(),
    )

    /** Normalized uppercase MAC addresses of motorcycles opted into automatic connection logging. */
    var autoLogBikes: Set<String>
        get() = _autoLogBikes.value
        set(value) {
            val normalized = value.mapNotNull(::normalizeBikeAddress).toSet()
            if (normalized != _autoLogBikes.value) {
                _autoLogBikes.value = normalized
                sp.edit().putStringSet(KEY_AUTO_LOG_BIKES, normalized).apply()
            }
        }

    val autoLogBikesFlow: StateFlow<Set<String>> = _autoLogBikes.asStateFlow()

    companion object {
        private const val NAME = "tvsride"
        private const val KEY_RIDE_MODE = "ride_mode"
        private const val KEY_RESUME_BOOT = "resume_on_boot"
        private const val KEY_LAST_ADDRESS = "last_address"
        private const val KEY_LAST_MODEL = "last_model"
        private const val KEY_RIDER_NAME = "rider_name"
        private const val KEY_ONLY_SMART_XONNECT = "only_smart_xonnect"
        private const val KEY_NAVIGATION_MIRRORING = "navigation_mirroring"
        private const val KEY_MIRROR_PHONE_CALLS = "mirror_phone_calls"
        private const val KEY_MIRROR_MESSAGES = "mirror_messages"
        private const val KEY_EXTRA_MAPS_PACKAGES = "extra_maps_packages"
        private const val KEY_EXTRA_MESSAGE_PACKAGES = "extra_message_packages"
        private const val KEY_EXTRA_CALL_PACKAGES = "extra_call_packages"
        private const val KEY_MIRROR_ANY_APP_NOTIFICATIONS = "mirror_any_app_notifications"
        private const val KEY_MIRROR_MESSAGE_TEXT = "mirror_message_text"
        private const val KEY_MIRROR_CALL_DETAILS = "mirror_call_details"
        private const val KEY_HOME_CARDS = "home_cards"
        private const val KEY_AUTO_CONNECT = "auto_connect"
        private const val KEY_OBSERVED_COMPANION = "observed_companion"
        private const val KEY_COMPANION_ASKED = "companion_asked"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_RONIN_KEEPALIVE = "ronin_keepalive"
        private const val KEY_FIND_MY_ENABLED = "find_my_enabled"
        private const val KEY_RECENT_DESTINATIONS = "recent_destinations"
        private const val KEY_PARKED_AT = "parked_at"
        private const val KEY_PARKED_LABEL = "parked_label"
        private const val KEY_TRIP_VIDEO_QUALITY = "trip_video_quality"
        private const val KEY_TRIP_FRAME_RATE = "trip_frame_rate"
        private const val DEFAULT_TRIP_QUALITY = "1080p"
        private const val DEFAULT_TRIP_FPS = 30
        private const val KEY_AUTO_LOG_BIKES = "auto_log_bikes"
        private const val KEY_SELECTED_MODEL_PREFIX = "selected_model_"

        fun normalizeBikeAddress(address: String?): String? =
            address?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)

        private fun modelKey(address: String) = "$KEY_SELECTED_MODEL_PREFIX$address"

        @Volatile
        private var instance: RidePrefs? = null

        fun load(context: Context): RidePrefs =
            instance ?: synchronized(this) {
                instance ?: RidePrefs(context.applicationContext)
                    .also { instance = it }
            }
    }
}

fun RidePrefs.isBikeAutoLogEnabled(address: String?): Boolean {
    val norm = RidePrefs.normalizeBikeAddress(address) ?: return false
    return norm in autoLogBikes
}

fun RidePrefs.setBikeAutoLogEnabled(address: String, enabled: Boolean) {
    val norm = RidePrefs.normalizeBikeAddress(address) ?: return
    autoLogBikes = if (enabled) autoLogBikes + norm else autoLogBikes - norm
}
