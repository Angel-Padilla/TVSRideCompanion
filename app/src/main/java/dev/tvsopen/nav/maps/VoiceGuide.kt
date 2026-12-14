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
                // setLanguage returns >= 0 when a voice for the locale exists.
                val ok = (tts?.setLanguage(Locale.getDefault()) ?: -1) >= 0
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
        val bucket = announceBucketFor(lastBucketM, p.distanceMeters) ?: return
        lastBucketM = bucket
        // Speak the ACTUAL distance, not the bucket edge: when navigation
        // starts (or reroutes) already inside the 350 m bucket — say 100 m
        // from the first turn — announcing "In 350 meters" would be flat
        // wrong. The bucket only decides WHEN to speak.
        val text = if (bucket > 60) {
            "In ${p.distanceMeters} meters, ${p.instruction}"
        } else {
            p.instruction
        }
        // No $text here: the instruction carries street names, and log
        // lines are exportable. Bucket + distance are enough to verify
        // announcement timing from an exported log.
        Log.i("VoiceGuide", "announce bucket=${bucket}m at=${p.distanceMeters}m")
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
}

/**
 * The guidance bucket to announce now, or null to stay quiet.
 *
 * Buckets are the distance thresholds (350/150/60 m) the rider crosses on
 * the way to a maneuver; each fires once per instruction. When the first
 * fix for an instruction is already deep inside a bucket — navigation
 * starts 100 m from the turn — the bucket that fires is the SMALLEST
 * threshold still >= the distance (150), not the largest (350): the
 * previous firstOrNull picked 350 and spoke a wrong "350 meters".
 * Pure and top-level so it is unit-testable without Android TTS.
 */
fun announceBucketFor(lastBucketM: Int, distanceMeters: Int): Int? {
    val thresholds = listOf(350, 150, 60)
    return thresholds
        .filter { it < lastBucketM && distanceMeters <= it }
        .minOrNull()
}
