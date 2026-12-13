// Spoken turn guidance for in-app navigation, via Android TTS (on-device,
// no network, no API key). Announces each maneuver at decreasing distance
// thresholds, like a conventional sat-nav.

package dev.tvsopen.nav.maps

import android.content.Context
import android.speech.tts.TextToSpeech
import dev.tvsopen.log.Log
import java.util.Locale

class VoiceGuide(context: Context) {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var lastInstruction: String? = null
    private var lastBucketM = Int.MAX_VALUE

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val ok = tts?.setLanguage(Locale.getDefault()) != TextToSpeech.LANG_NOT_SUPPORTED &&
                    tts?.setLanguage(Locale.getDefault()) != TextToSpeech.LANG_NOT_AVAILABLE
                ready = ok
                if (!ok) Log.w("VoiceGuide", "TTS language unavailable")
            }
        }
    }

    /** Announce [p] when its distance-to-turn crosses a guidance threshold. */
    fun maybeAnnounce(p: NavProgress) {
        if (p.instruction != lastInstruction) {
            lastInstruction = p.instruction
            lastBucketM = Int.MAX_VALUE
        }
        val bucket = THRESHOLDS_M.firstOrNull { lastBucketM > it && p.distanceMeters <= it }
            ?: return
        lastBucketM = bucket
        val text = if (bucket >= 60) "In $bucket meters, ${p.instruction}" else p.instruction
        if (ready) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "inapp-nav")
        }
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }

    private companion object {
        val THRESHOLDS_M = listOf(350, 150, 60)
    }
}
