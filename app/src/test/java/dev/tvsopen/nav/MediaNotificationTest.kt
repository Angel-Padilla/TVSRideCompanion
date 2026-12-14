package dev.tvsopen.nav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaNotificationTest {

    @Test
    fun `a player notification is music`() {
        assertTrue(MapsNotificationListener.isMediaNotification("transport", null))
        assertTrue(MapsNotificationListener.isMediaNotification(null, "android.app.Notification\$MediaStyle"))
    }

    @Test
    fun `an incoming call is never music, even with a media style`() {
        assertFalse(MapsNotificationListener.isMediaNotification("call", null))
        assertFalse(MapsNotificationListener.isMediaNotification("call", "android.app.Notification\$MediaStyle"))
    }

    @Test
    fun `messages and plain notifications are not music`() {
        assertFalse(MapsNotificationListener.isMediaNotification("msg", null))
        assertFalse(MapsNotificationListener.isMediaNotification(null, "android.app.Notification\$CallStyle"))
    }
}
