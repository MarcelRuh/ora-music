package app.oramusic.playback

import android.media.audiofx.LoudnessEnhancer
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi

/** Hebt leise Titel an (Lautstärke angleichen). Leiser geht über die Lautstärke des Players. */
@UnstableApi
internal class Boost {
    private var enhancer: LoudnessEnhancer? = null
    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    private var current = 0

    fun set(audioSessionId: Int, mb: Int) {
        // Beim Ausblenden ändert sich nur die Lautstärke, nicht die Anhebung
        if (mb == current && (mb <= 0 || audioSessionId == sessionId)) return
        try {
            if (mb <= 0) {
                enhancer?.enabled = false
                current = 0
                return
            }
            if (audioSessionId == C.AUDIO_SESSION_ID_UNSET) return
            if (audioSessionId != sessionId) release()
            val e = enhancer ?: LoudnessEnhancer(audioSessionId).also { enhancer = it; sessionId = audioSessionId }
            e.setTargetGain(mb)
            e.enabled = true
            current = mb
        } catch (_: RuntimeException) {
            // Effekt auf diesem Gerät nicht verfügbar: dann nur absenken, nie anheben
            release()
        }
    }

    fun release() {
        try { enhancer?.release() } catch (_: RuntimeException) { }
        enhancer = null
        sessionId = C.AUDIO_SESSION_ID_UNSET
        current = 0
    }
}
