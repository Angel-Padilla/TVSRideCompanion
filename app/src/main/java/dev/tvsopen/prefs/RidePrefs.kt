// Small persisted settings that outlive the process.
//
// Separate from ui.theme.ThemePrefs because these affect behaviour rather than
// appearance, and the ride state in particular is read by a BroadcastReceiver
// that runs with no UI and no Activity.

package dev.tvsopen.prefs

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class RidePrefs private constructor(private val ctx: Context) {

    private val sp = ctx.applicationContext
        .getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** Observable for Compose. */
    var rideMode by mutableStateOf(sp.getBoolean(KEY_RIDE_MODE, false))
        private set

    /** True when the user opted into reconnecting after a reboot. */
    var resumeOnBoot by mutableStateOf(sp.getBoolean(KEY_RESUME_BOOT, false))
        private set

    /**
     * Named `updateX`, not `setX`: a `private set` on a delegated `var` already
     * generates a `setX(Z)V` method, so a `fun setRideMode(Boolean)` collides
     * with it at the JVM signature level and fails the build.
     */
    fun updateRideMode(on: Boolean) {
        rideMode = on
        sp.edit().putBoolean(KEY_RIDE_MODE, on).apply()
    }

    fun updateResumeOnBoot(on: Boolean) {
        resumeOnBoot = on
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

    /** Navigation mirroring is the product default; preserve an explicit opt-out. */
    var navigationMirroring: Boolean
        get() = sp.getBoolean(KEY_NAVIGATION_MIRRORING, true)
        set(value) { sp.edit().putBoolean(KEY_NAVIGATION_MIRRORING, value).apply() }

    /** Mirror incoming phone calls to the cluster (caller name/number). */
    var mirrorPhoneCalls: Boolean
        get() = sp.getBoolean(KEY_MIRROR_PHONE_CALLS, true)
        set(value) { sp.edit().putBoolean(KEY_MIRROR_PHONE_CALLS, value).apply() }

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

    /** User override for Home cards; null means use the model defaults. */
    var homeCardsOverride: Set<String>?
        get() = if (sp.contains(KEY_HOME_CARDS))
            sp.getStringSet(KEY_HOME_CARDS, emptySet()) ?: emptySet()
        else null
        set(value) {
            sp.edit().apply {
                if (value == null) remove(KEY_HOME_CARDS)
                else putStringSet(KEY_HOME_CARDS, value)
            }.apply()
        }

    /** Opt-in: connect when Android sees the associated vehicle in range. */
    var autoConnect: Boolean
        get() = sp.getBoolean(KEY_AUTO_CONNECT, false)
        set(value) { sp.edit().putBoolean(KEY_AUTO_CONNECT, value).apply() }

    /** Address currently watched through CompanionDeviceManager. */
    var observedCompanion: String?
        get() = sp.getString(KEY_OBSERVED_COMPANION, null)
        set(value) { sp.edit().putString(KEY_OBSERVED_COMPANION, value).apply() }

    /** Addresses for which the system association dialog was already shown. */
    var companionAsked: Set<String>
        get() = sp.getStringSet(KEY_COMPANION_ASKED, emptySet()) ?: emptySet()
        set(value) { sp.edit().putStringSet(KEY_COMPANION_ASKED, value).apply() }

    /** Keep the screen awake while the app is open — for testing only. */
    var keepScreenOn by mutableStateOf(sp.getBoolean(KEY_KEEP_SCREEN_ON, false))
        private set

    fun updateKeepScreenOn(on: Boolean) {
        keepScreenOn = on
        sp.edit().putBoolean(KEY_KEEP_SCREEN_ON, on).apply()
    }

    /** Mirror message/app notifications (sender and count, never the message text). */
    var mirrorMessages: Boolean
        get() = sp.getBoolean(KEY_MIRROR_MESSAGES, false)
        set(value) { sp.edit().putBoolean(KEY_MIRROR_MESSAGES, value).apply() }

    /**
     * Local profile name; observable so the More footer updates on
     * save/clear without waiting for an unrelated recomposition.
     */
    var riderName by mutableStateOf(sp.getString(KEY_RIDER_NAME, null))
        private set

    fun updateRiderName(value: String?) {
        val trimmed = value?.trim()?.takeIf { it.isNotEmpty() }
        riderName = trimmed
        sp.edit().apply {
            if (trimmed == null) remove(KEY_RIDER_NAME) else putString(KEY_RIDER_NAME, trimmed)
        }.apply()
    }

    /**
     * Find-my-scooter toggle, persisted so the service can re-sync it on
     * every CONNECTED (a toggle made while disconnected must not vanish).
     */
    var findMyEnabled by mutableStateOf(sp.getBoolean(KEY_FIND_MY_ENABLED, false))
        private set

    fun updateFindMyEnabled(on: Boolean) {
        findMyEnabled = on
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
        private const val KEY_FIND_MY_ENABLED = "find_my_enabled"
        private const val KEY_RECENT_DESTINATIONS = "recent_destinations"
        private const val KEY_PARKED_AT = "parked_at"
        private const val KEY_PARKED_LABEL = "parked_label"
        private const val KEY_SELECTED_MODEL_PREFIX = "selected_model_"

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
