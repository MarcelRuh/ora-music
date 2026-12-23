package app.oramusic

import app.oramusic.data.Track
import app.oramusic.playback.DataSaver
import app.oramusic.playback.PlaybackTuning
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTuningTest {
    @Test fun dataSaverOnlyForStreamsThatAreNotDownloaded() {
        assertNull(PlaybackTuning.streamKbps(DataSaver.OFF, metered = true, downloaded = false, kbps = 128))
        assertNull(PlaybackTuning.streamKbps(DataSaver.MOBILE, metered = false, downloaded = false, kbps = 128))
        assertEquals(128, PlaybackTuning.streamKbps(DataSaver.MOBILE, metered = true, downloaded = false, kbps = 128))
        assertEquals(96, PlaybackTuning.streamKbps(DataSaver.ALWAYS, metered = false, downloaded = false, kbps = 96))
        // Heruntergeladen: immer Original aus dem Handy-Speicher
        assertNull(PlaybackTuning.streamKbps(DataSaver.ALWAYS, metered = true, downloaded = true, kbps = 96))
    }

    @Test fun kbpsSnapsToChoices() {
        assertEquals(96, PlaybackTuning.snapKbps(10))
        assertEquals(128, PlaybackTuning.snapKbps(130))
        assertEquals(192, PlaybackTuning.snapKbps(320))
    }

    @Test fun bitrateIsAppendedOrReplaced() {
        assertEquals("http://h:8080/api/tracks/t_1/stream?bitrate=128",
            PlaybackTuning.withBitrate("http://h:8080/api/tracks/t_1/stream", 128))
        assertEquals("http://h/s?a=1&bitrate=96",
            PlaybackTuning.withBitrate("http://h/s?a=1&bitrate=192", 96))
        assertTrue(PlaybackTuning.hasBitrate("a=1&bitrate=96"))
        assertFalse(PlaybackTuning.hasBitrate("a=1"))
        assertFalse(PlaybackTuning.hasBitrate(null))
    }

    @Test fun gainLowersWithVolumeAndBoostsWithEnhancer() {
        assertEquals(PlaybackTuning.Gain(1f, 0), PlaybackTuning.gain(-6.0, enabled = false))
        assertEquals(PlaybackTuning.Gain(1f, 0), PlaybackTuning.gain(null, enabled = true))
        val down = PlaybackTuning.gain(-6.0, enabled = true)
        assertEquals(0.501f, down.volume, 0.001f)
        assertEquals(0, down.boostMb)
        assertEquals(PlaybackTuning.Gain(1f, 300), PlaybackTuning.gain(3.0, enabled = true))
        // Anheben hoechstens +6 dB
        assertEquals(PlaybackTuning.Gain(1f, 600), PlaybackTuning.gain(11.0, enabled = true))
        // Unsinnige Werte werden begrenzt
        assertEquals(0.1f, PlaybackTuning.gain(-80.0, enabled = true).volume, 0.001f)
    }

    @Test fun trackReadsGainFromServer() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(-4.5, json.decodeFromString<Track>("""{"id":"t_1","title":"A","gain_db":-4.5}""").gainDb!!, 0.0001)
        assertNull(json.decodeFromString<Track>("""{"id":"t_1","title":"A"}""").gainDb)
    }

    @Test fun refusedConversionFallsBackToOriginalOnlyWhenThatCanHelp() {
        assertTrue(PlaybackTuning.retryOriginal(128, 503)) // Umwandlung auf dem Server ausgelastet
        assertTrue(PlaybackTuning.retryOriginal(128, 422))
        assertFalse(PlaybackTuning.retryOriginal(128, 401)) // Anmeldung abgelaufen
        assertFalse(PlaybackTuning.retryOriginal(128, 403))
        assertFalse(PlaybackTuning.retryOriginal(128, null)) // kein Netz
        assertFalse(PlaybackTuning.retryOriginal(null, 503)) // war schon das Original
        assertFalse(PlaybackTuning.retryOriginal(0, 503))
    }
}
