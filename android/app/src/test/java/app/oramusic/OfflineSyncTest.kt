package app.oramusic

import androidx.media3.exoplayer.offline.Download
import app.oramusic.data.ApiException
import app.oramusic.data.Track
import app.oramusic.offline.FolderSnap
import app.oramusic.offline.OfflineIndex
import app.oramusic.offline.OfflineKeys
import app.oramusic.offline.OfflinePlan
import app.oramusic.offline.OfflineSync
import app.oramusic.offline.Pin
import app.oramusic.offline.Resolved
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OfflineSyncTest {
    @Test fun addsMissingAndFailedRemovesUnneeded() {
        val plan = OfflineSync.plan(
            needed = setOf("neu", "fertig", "fehler"),
            existing = mapOf(
                "fertig" to Download.STATE_COMPLETED,
                "fehler" to Download.STATE_FAILED,
                "alt" to Download.STATE_COMPLETED,
            ),
        )
        assertEquals(OfflinePlan(add = listOf("neu", "fehler"), remove = listOf("alt")), plan)
    }

    @Test fun unfinishedDownloadsFromEarlierSessionAreResumed() {
        for (state in listOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING)) {
            val plan = OfflineSync.plan(setOf("a"), mapOf("a" to state))
            assertTrue(plan.resume)
            assertTrue(plan.add.isEmpty())
        }
        // alles fertig: Dienst nicht unnoetig starten
        assertEquals(OfflinePlan(), OfflineSync.plan(setOf("a"), mapOf("a" to Download.STATE_COMPLETED)))
        assertEquals(OfflinePlan(), OfflineSync.plan(emptySet(), emptyMap()))
    }

    @Test fun trackBeingRemovedIsDownloadedAgainWhenNeeded() {
        assertEquals(listOf("a"), OfflineSync.plan(setOf("a"), mapOf("a" to Download.STATE_REMOVING)).add)
    }

    @Test fun checkLibraryBeforeAcceptingRemoteRemovals() {
        val old = listOf("a", "b")
        assertTrue(OfflineSync.losesTracks(old, null))
        assertTrue(OfflineSync.losesTracks(old, emptyList()))
        assertTrue(OfflineSync.losesTracks(old, listOf("b", "c")))
        assertFalse(OfflineSync.losesTracks(old, listOf("b", "a", "c")))
    }

    @Test fun existingOrphanDownloadsReceiveCoversWithoutChangingTheirMetadata() {
        val cover = "/api/covers/c_new?sig=x"
        val song = Track("a", "Lokaler Titel", artist = "Band")
        val idx = OfflineIndex(
            tracks = mapOf("a" to song, "b" to Track("b", "B", coverUrl = "/api/covers/a_old?sig=x"),
                "c" to Track("c", "C", coverUrl = cover)),
            unassigned = setOf("a", "b", "c", "d"),
        )
        assertEquals(listOf("a", "b", "d"), OfflineSync.missingDetails(idx))
        val found = listOf("a", "b", "d", "entfernt").associateWith { Track(it, "Server", coverUrl = cover, position = 1) }
        val updated = OfflineSync.describeOrphans(idx, found)
        assertEquals(song.copy(coverUrl = cover), updated.tracks["a"])
        assertEquals(Track("d", "Server", coverUrl = cover), updated.tracks["d"])
        assertEquals(idx.unassigned, updated.tracks.keys)
        assertTrue(OfflineSync.missingDetails(updated).isEmpty())
        assertTrue(OfflineSync.describeOrphans(updated, found) === updated)
    }

    @Test fun partialFolderWalkAddsNewSongsAndKeepsUnvisitedTracks() {
        val old = listOf("a", "b")
        val scanned = listOf("a", "c", "c")
        assertEquals(listOf("a", "b", "c"), OfflineSync.folderIds(old, scanned, complete = false))
        assertEquals(listOf("a", "c"), OfflineSync.folderIds(old, scanned, complete = true))
    }

    @Test fun remountBetweenReadAndStatusNeverDropsAPin() = runTest {
        val old = Pin("Musik", trackIds = listOf("a"))
        for (missing in listOf(true, false)) {
            var reads = 0
            val result = OfflineSync.refresh(mapOf("f:" to old), { _, _ ->
                if (++reads == 1) {
                    if (missing) throw ApiException(404, "NOT_FOUND", "Ordner fehlt")
                    Resolved(old.copy(trackIds = emptyList()))
                } else Resolved(old)
            }) { true }
            assertEquals(2, reads)
            assertTrue(result.isEmpty())
        }
    }

    @Test fun onlyConfirmedRemovalsAndSafeAdditionsAreApplied() = runTest {
        val old = Pin("Musik", trackIds = listOf("a"))
        val snapshot = mapOf("weg" to old, "neu" to old, "fehler" to old)
        for (safe in listOf(false, true)) {
            val result = OfflineSync.refresh(snapshot, { key, _ ->
                when (key) {
                    "weg" -> throw ApiException(404, "NOT_FOUND", "Gelöscht")
                    "neu" -> Resolved(old.copy(trackIds = listOf("a", "b")))
                    else -> throw ApiException(422, "INVALID_REQUEST", "Ungültig")
                }
            }, known = { it }) { safe }
            assertEquals(if (safe) setOf("weg", "neu") else setOf("neu"), result.keys)
            if (safe) assertTrue(result.getValue("weg").pin == null)
        }
    }

    @Test fun lastListRemovedDeletesEverything() {
        assertTrue(OfflineSync.plan(emptySet(), mapOf("a" to Download.STATE_COMPLETED)).removeAll)
    }

    @Test fun damagedIndexNeverDeletesDownloads() {
        val existing = mapOf("a" to Download.STATE_COMPLETED, "b" to Download.STATE_COMPLETED)
        val recovered = OfflineSync.restore(null, existing.keys)
        val empty = OfflineSync.plan(emptySet(), existing, recovered.unassigned)
        assertFalse(empty.removeAll)
        assertTrue(empty.remove.isEmpty())
        val partly = OfflineSync.plan(setOf("a", "c"), existing, recovered.unassigned)
        assertTrue(partly.remove.isEmpty())
        assertEquals(listOf("c"), partly.add)
    }

    @Test fun onlyReassignedDownloadsCanBeRemovedAfterRestart() {
        val existing = mapOf("a" to Download.STATE_COMPLETED, "b" to Download.STATE_COMPLETED)
        val recovered = OfflineSync.restore(null, existing.keys)
        val saved = OfflineSync.assign(recovered.copy(pins = mapOf("fav" to Pin("Favoriten", trackIds = listOf("a")))))
        val json = Json.encodeToString(OfflineIndex.serializer(), saved)
        val restored = OfflineSync.restore(Json.decodeFromString(OfflineIndex.serializer(), json), existing.keys)
        assertEquals(setOf("b"), restored.unassigned)
        assertEquals(OfflinePlan(remove = listOf("a")), OfflineSync.plan(emptySet(), existing, restored.unassigned))
        assertEquals(OfflineIndex(), OfflineSync.restore(null, emptySet()))
        assertEquals(OfflineIndex(), Json.decodeFromString(OfflineIndex.serializer(), """{"pins":{}}"""))
    }

    private val music = Pin("Musik", trackIds = listOf("a", "b", "c"))

    /** Abgleich mit [server] als Stand auf dem Server, danach in den Index übernommen. */
    private suspend fun sync(
        cur: OfflineIndex,
        server: Map<String, Pin?>,
        catalog: Set<String>,
        stored: Set<String> = setOf("a", "b", "c"),
    ): OfflineIndex = OfflineSync.merge(
        cur,
        OfflineSync.refresh(cur.pins, { key, _ -> Resolved(server[key]) }, known = { it intersect catalog }) { true },
        stored,
    )

    @Test fun vanishedSubfolderKeepsItsDownloads() = runTest {
        val folder = OfflineKeys.folder("Musik")
        val cur = OfflineIndex(pins = mapOf(folder to music), tracks = listOf("a", "b", "c").associateWith { Track(it, "T$it") })
        val after = sync(cur, mapOf(folder to music.copy(trackIds = listOf("a"))), catalog = setOf("a"))
        assertEquals(listOf("a"), after.pins.getValue(folder).trackIds)
        assertEquals(setOf("b", "c"), after.unassigned)
        assertEquals("Tb", after.tracks.getValue("b").title)
        val existing = mapOf("a" to Download.STATE_COMPLETED, "b" to Download.STATE_COMPLETED, "c" to Download.STATE_COMPLETED)
        assertEquals(OfflinePlan(), OfflineSync.plan(after.pins.getValue(folder).trackIds.toSet(), existing, after.unassigned))
        // Unterordner wieder da: die Titel gehören von selbst wieder zur Liste
        val back = sync(after, mapOf(folder to music), catalog = setOf("a", "b", "c"))
        assertTrue(back.unassigned.isEmpty())
        assertEquals(music.trackIds, back.pins.getValue(folder).trackIds)
    }

    @Test fun titlesStillInCatalogAreReallyRemoved() = runTest {
        val key = OfflineKeys.playlist("p_1")
        val after = sync(OfflineIndex(pins = mapOf(key to music)), mapOf(key to music.copy(trackIds = listOf("a"))), setOf("a", "b"))
        assertEquals(setOf("c"), after.unassigned)
        val existing = mapOf("a" to Download.STATE_COMPLETED, "b" to Download.STATE_COMPLETED, "c" to Download.STATE_COMPLETED)
        assertEquals(listOf("b"), OfflineSync.plan(setOf("a"), existing, after.unassigned).remove)
    }

    @Test fun vanishedFolderAndAlbumStayWhilePlaylistGoes() = runTest {
        val folder = OfflineKeys.folder("Musik")
        val album = OfflineKeys.album("a_1")
        val list = OfflineKeys.playlist("p_1")
        val cur = OfflineIndex(
            pins = mapOf(folder to music, album to music, list to music.copy(trackIds = listOf("c", "d"))),
            folders = mapOf("Musik" to FolderSnap("Musik")),
        )
        val gone = sync(cur, emptyMap(), catalog = emptySet(), stored = setOf("a", "b", "c", "d"))
        assertEquals(setOf(folder, album), gone.pins.keys)
        assertTrue(gone.pins.values.all { it.missing && it.trackIds == music.trackIds })
        assertEquals(setOf("Musik"), gone.folders.keys)
        assertEquals(setOf("d"), gone.unassigned)
        // Wieder gefunden: Hinweis verschwindet
        assertFalse(sync(gone, mapOf(folder to music, album to music), emptySet()).pins.values.any { it.missing })
        // Alle Titel liegen woanders im Katalog: Der Ordner wurde wirklich aufgelöst
        assertTrue(sync(cur, emptyMap(), catalog = setOf("a", "b", "c", "d")).pins.isEmpty())
    }

    @Test fun failedCatalogCheckChangesNothing() = runTest {
        val less = Resolved(music.copy(trackIds = listOf("a")))
        val result = OfflineSync.refresh(
            mapOf("f:x" to music), { _, _ -> less }, known = { throw ApiException(0, "NETWORK", "Keine Verbindung") },
        ) { true }
        assertTrue(result.isEmpty())
        // Ohne Katalogprüfung (alter Aufruf) gilt kein Titel als bestätigt
        assertEquals(setOf("b", "c"), OfflineSync.refresh(mapOf("f:x" to music), { _, _ -> less }) { true }.getValue("f:x").unconfirmed)
    }

    @Test fun catalogIsAskedBeforeTheSecondRead() = runTest {
        val steps = ArrayList<String>()
        OfflineSync.refresh(
            mapOf("f:x" to music),
            { _, _ -> steps += "lesen"; Resolved(music.copy(trackIds = listOf("a"))) },
            known = { steps += "katalog $it"; it },
        ) { steps += "status"; true }
        assertEquals(listOf("lesen", "status", "katalog [b, c]", "lesen"), steps)
    }

    @Test fun titlesWithoutDownloadAreNotListedAsOrphans() = runTest {
        val key = OfflineKeys.album("a_1")
        val after = sync(OfflineIndex(pins = mapOf(key to music)), mapOf(key to music.copy(trackIds = listOf("a"))), emptySet(), stored = setOf("a", "b"))
        assertEquals(setOf("b"), after.unassigned)
    }

    @Test fun listUnpinnedDuringSyncStaysRemoved() = runTest {
        val key = OfflineKeys.album("a_1")
        assertTrue(OfflineSync.merge(OfflineIndex(), mapOf(key to Resolved(music)), setOf("a")).pins.isEmpty())
    }

    @Test fun orphansAreSortedAndOnlyDiscardedOnRequest() {
        val idx = OfflineIndex(
            pins = mapOf(OfflineKeys.album("a_1") to Pin("Album", trackIds = listOf("x"))),
            tracks = mapOf(
                "x" to Track("x", "X"),
                "a" to Track("a", "Zwei", artist = "Band", album = "LP", trackNo = 2),
                "b" to Track("b", "Eins", artist = "band", album = "LP", trackNo = 1),
            ),
            unassigned = setOf("a", "b", "ohne"),
        )
        val list = OfflineSync.orphans(idx, playable = setOf("a", "b")) { if (it == "a") 10L else 5L }
        assertEquals(listOf("b", "a", "ohne"), list.map { it.id })
        assertEquals(20L, list.sumOf { it.bytes })
        assertFalse(list.last().playable)
        val left = OfflineSync.discard(idx, setOf("a", "x"))
        assertEquals(setOf("b", "ohne"), left.unassigned)
        assertEquals(setOf("x", "b"), left.tracks.keys)
        assertEquals(idx.pins, left.pins)
    }
}
