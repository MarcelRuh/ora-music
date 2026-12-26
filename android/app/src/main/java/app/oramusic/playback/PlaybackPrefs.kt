package app.oramusic.playback

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.pow

/** Datensparmodus: wann der Server Titel als kleinere MP3 schicken soll. */
enum class DataSaver { OFF, MOBILE, ALWAYS }

/**
 * Wiedergabe-Einstellungen auf dem Handy (nicht geheim, deshalb normale SharedPreferences):
 * Lautstaerke angleichen, Überblendung, Datensparmodus und dessen Qualitaet.
 */
class PlaybackPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ora_prefs", Context.MODE_PRIVATE)

    private val _normalize = MutableStateFlow(prefs.getBoolean(KEY_NORMALIZE, true))
    val normalize: StateFlow<Boolean> = _normalize.asStateFlow()

    private val _dataSaver = MutableStateFlow(
        DataSaver.entries.firstOrNull { it.name == prefs.getString(KEY_SAVER, null) } ?: DataSaver.MOBILE
    )
    val dataSaver: StateFlow<DataSaver> = _dataSaver.asStateFlow()

    private val _kbps = MutableStateFlow(PlaybackTuning.snapKbps(prefs.getInt(KEY_KBPS, PlaybackTuning.DEFAULT_KBPS)))
    val kbps: StateFlow<Int> = _kbps.asStateFlow()

    private val _crossfade = MutableStateFlow(Crossfade.snap(prefs.getInt(KEY_CROSSFADE, 0)))
    /** Überblendung zwischen Titeln in Sekunden, 0 = nahtlos ohne Überblendung. */
    val crossfade: StateFlow<Int> = _crossfade.asStateFlow()

    /** So heißt dieses Gerät beim Fortsetzen auf einem anderen Gerät. */
    val device: String by lazy {
        val tag = prefs.getString(KEY_DEVICE_TAG, null)
            ?: "%04x".format(kotlin.random.Random.nextInt(0x10000)).also { prefs.edit { putString(KEY_DEVICE_TAG, it) } }
        DeviceLabel.make(Build.MODEL.orEmpty(), tag)
    }

    fun setCrossfade(seconds: Int) {
        val v = Crossfade.snap(seconds)
        prefs.edit { putInt(KEY_CROSSFADE, v) }
        _crossfade.value = v
    }

    fun setNormalize(on: Boolean) {
        prefs.edit { putBoolean(KEY_NORMALIZE, on) }
        _normalize.value = on
    }

    fun setDataSaver(mode: DataSaver) {
        prefs.edit { putString(KEY_SAVER, mode.name) }
        _dataSaver.value = mode
    }

    fun setKbps(value: Int) {
        val v = PlaybackTuning.snapKbps(value)
        prefs.edit { putInt(KEY_KBPS, v) }
        _kbps.value = v
    }

    private companion object {
        const val KEY_NORMALIZE = "normalize"
        const val KEY_CROSSFADE = "crossfade"
        const val KEY_DEVICE_TAG = "device_tag"
        const val KEY_SAVER = "data_saver"
        const val KEY_KBPS = "data_saver_kbps"
    }
}

/** Reine Logik ohne Android-Abhaengigkeit (Unit-Tests). */
object PlaybackTuning {
    val KBPS_CHOICES = listOf(96, 128, 192)
    const val DEFAULT_KBPS = 128
    /** Mehr als +6 dB wird nicht angehoben (Begrenzer im LoudnessEnhancer). */
    const val MAX_BOOST_DB = 6.0

    fun snapKbps(value: Int): Int = KBPS_CHOICES.minBy { kotlin.math.abs(it - value) }

    /**
     * Bitrate fuer einen Stream oder null (Original). Heruntergeladene Titel kommen immer
     * unveraendert aus dem Handy-Speicher.
     */
    fun streamKbps(mode: DataSaver, metered: Boolean, downloaded: Boolean, kbps: Int): Int? = when {
        downloaded -> null
        mode == DataSaver.ALWAYS -> snapKbps(kbps)
        mode == DataSaver.MOBILE && metered -> snapKbps(kbps)
        else -> null
    }

    /** Haengt ?bitrate= an die Stream-Adresse an (vorhandene bitrate wird ersetzt). */
    fun withBitrate(uri: String, kbps: Int): String {
        val hashAt = uri.indexOf('#')
        val main = if (hashAt >= 0) uri.substring(0, hashAt) else uri
        val fragment = if (hashAt >= 0) uri.substring(hashAt) else ""
        val q = main.indexOf('?')
        val path = if (q >= 0) main.substring(0, q) else main
        val params = if (q >= 0) main.substring(q + 1).split('&').filter { it.isNotEmpty() && !it.startsWith("bitrate=") } else emptyList()
        return path + "?" + (params + "bitrate=$kbps").joinToString("&") + fragment
    }

    /**
     * Umgewandelter Stream abgelehnt: mit dem Original weitermachen? Nicht bei abgelaufener
     * Anmeldung (401/403) – die trifft das Original genauso.
     */
    fun retryOriginal(kbps: Int?, httpStatus: Int?): Boolean =
        kbps != null && kbps > 0 && httpStatus != null && httpStatus != 401 && httpStatus != 403

    /** Wird fuer diese Stream-Adresse umgewandelt? */
    fun hasBitrate(query: String?): Boolean =
        query?.split('&')?.any { it.startsWith("bitrate=") } == true

    /**
     * Wie wird ein Titel angeglichen? Leiser ueber die Player-Lautstaerke (0..1),
     * lauter ueber den LoudnessEnhancer (Millibel, hoechstens +6 dB).
     */
    data class Gain(val volume: Float, val boostMb: Int)

    fun gain(gainDb: Double?, enabled: Boolean): Gain {
        if (!enabled || gainDb == null || gainDb.isNaN()) return Gain(1f, 0)
        val g = gainDb.coerceIn(-20.0, 12.0)
        return if (g <= 0.0) {
            Gain(10.0.pow(g / 20.0).toFloat(), 0)
        } else {
            Gain(1f, (minOf(g, MAX_BOOST_DB) * 100).toInt())
        }
    }
}
