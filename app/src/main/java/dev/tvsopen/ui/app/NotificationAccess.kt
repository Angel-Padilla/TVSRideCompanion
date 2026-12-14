package dev.tvsopen.ui.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import dev.tvsopen.nav.MapsNotificationListener

/** Notification-listener access: a Settings toggle, not a runtime permission. */
internal object NotificationAccess {

    /**
     * Whether this app's listener is enabled. A provider query, so callers
     * cache it rather than asking on every recomposition.
     */
    fun isGranted(ctx: Context): Boolean {
        // Entries are "package/class" (or ComponentInfo{package/class}), never a
        // bare package name. Comparing the whole entry to packageName always
        // returned false, so the More screen claimed access was missing even
        // after the rider granted it.
        val entries = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
            ?.split(':')
            ?: return false
        return entries.any { entry ->
            val pkg = ComponentName.unflattenFromString(entry)?.packageName
                ?: entry.removePrefix("ComponentInfo{").substringBefore('/')
            pkg.equals(ctx.packageName, ignoreCase = true)
        }
    }

    /** Open this listener's settings page, falling back to the list of listeners. */
    fun openSettings(ctx: Context) {
        val component = ComponentName(ctx, MapsNotificationListener::class.java)
        val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
        runCatching { ctx.startActivity(detail) }.onFailure {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                .onFailure {
                    Toast.makeText(
                        ctx,
                        "Open notification access from system settings",
                        Toast.LENGTH_LONG,
                    ).show()
                }
        }
    }
}
