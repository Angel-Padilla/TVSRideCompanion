// Cluster buttons, replayed on the phone.
//
// The cluster sends a single command byte and expects the *phone* to act: the
// spec's wording for the stock implementation is that the cluster is a remote
// control, not a player. Both families use the same command map
// (`BluetoothUtil.getMusicCommandType`, dex-verified):
//
//   0 play, 1 pause, 2 toggle, 3 next, 4 previous, 5 volume up, 6 volume down
//
// Dispatch goes through AudioManager rather than a MediaSession, which is what
// the stock app does: it requires no playback session of our own to exist, and
// it works while another app is playing.

package dev.tvsopen.transport

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.telecom.TelecomManager
import android.view.KeyEvent
import dev.tvsopen.log.Log

/** Replays `0x6B` media-key commands through the system audio stack. */
class MediaKeys(context: Context) {

    private val audio: AudioManager? =
        context.applicationContext.getSystemService(AudioManager::class.java)

    /**
     * Handle one command byte. Returns false for a command this build does not
     * map, so the caller can log it once rather than silently dropping it.
     */
    fun handle(command: Int): Boolean {
        val am = audio ?: return false
        when (command) {
            0 -> return mediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
            1 -> return mediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE)
            2 -> return mediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            3 -> return mediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
            4 -> return mediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            5 -> return adjustVolume(am, AudioManager.ADJUST_RAISE)
            6 -> return adjustVolume(am, AudioManager.ADJUST_LOWER)
            else -> {
                Log.d(TAG, "unknown media command $command")
                return false
            }
        }
    }

    private fun mediaKey(am: AudioManager, code: Int): Boolean {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, code)
        val up = KeyEvent(KeyEvent.ACTION_UP, code)
        return runCatching {
            am.dispatchMediaKeyEvent(down)
            am.dispatchMediaKeyEvent(up)
            true
        }.onFailure { Log.w(TAG, "media key $code failed: ${it.message}") }
            .getOrDefault(false)
    }

    private fun adjustVolume(am: AudioManager, direction: Int): Boolean = runCatching {
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        true
    }.onFailure { Log.w(TAG, "volume adjust failed: ${it.message}") }
        .getOrDefault(false)

    companion object {
        private const val TAG = "MediaKeys"
    }
}

/**
 * The cluster's call switch, from `0x10` byte 12.
 *
 * Values, dex-verified: 1 accept, 2 reject, 3 reject with SMS, 4 voice assist.
 * The stock app edge-triggers answer/reject on 1 and 2 only.
 *
 * With `ANSWER_PHONE_CALLS` granted, accept and reject go through
 * [TelecomManager]. Without it this falls back to a headset-hook key event,
 * the button a wired headset exposes: the dialer answers on the first press
 * and ends on the next, so on that path "reject" on a ringing call answers it.
 */
class CallButtons(context: Context) {

    private val app = context.applicationContext
    private val audio: AudioManager? = app.getSystemService(AudioManager::class.java)
    private val telecom: TelecomManager? = app.getSystemService(TelecomManager::class.java)

    fun handle(switchValue: Int): Boolean {
        val am = audio ?: return false
        return when (switchValue) {
            1 -> {
                Log.i(TAG, "cluster call switch: accept")
                telecomCall(accept = true) ?: hook(am)
            }
            2 -> {
                Log.i(TAG, "cluster call switch: reject/end")
                telecomCall(accept = false) ?: hook(am)
            }
            3 -> {
                // Reject-with-SMS needs the dialer's own template; a headset
                // button cannot select it. Logged rather than faked.
                Log.i(TAG, "cluster call switch: reject with SMS (not supported without dialer role)")
                false
            }
            4 -> {
                Log.i(TAG, "cluster call switch: voice assist")
                runCatching {
                    am.dispatchMediaKeyEvent(
                        KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOICE_ASSIST),
                    )
                    am.dispatchMediaKeyEvent(
                        KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOICE_ASSIST),
                    )
                }.isSuccess
            }
            else -> {
                Log.d(TAG, "call switch value $switchValue is not a command")
                false
            }
        }
    }

    /**
     * Answer or end the call through [TelecomManager], which needs
     * `ANSWER_PHONE_CALLS` (API 28+ for ending). Null when that is not
     * available, so the caller falls back to the headset hook.
     */
    // Both calls are deprecated from API 29 in favour of an InCallService,
    // which only the default dialer can be; they still work for this.
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun telecomCall(accept: Boolean): Boolean? {
        val tm = telecom
        val usable = tm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            app.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        if (!usable) return null
        return runCatching {
            if (accept) {
                tm!!.acceptRingingCall()
                true
            } else {
                tm!!.endCall()
            }
        }.onFailure { Log.w(TAG, "telecom call control failed: ${it.message}") }
            .getOrNull()
    }

    private fun hook(am: AudioManager): Boolean = runCatching {
        am.dispatchMediaKeyEvent(
            KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK),
        )
        am.dispatchMediaKeyEvent(
            KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_HEADSETHOOK),
        )
        true
    }.onFailure { Log.w(TAG, "headset hook failed: ${it.message}") }
        .getOrDefault(false)

    companion object {
        private const val TAG = "CallButtons"
    }
}