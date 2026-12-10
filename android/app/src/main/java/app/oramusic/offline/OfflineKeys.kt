package app.oramusic.offline

/** Reine Logik fuer den Offline-Speicher, ohne Android-Abhaengigkeit (Unit-Tests). */
object OfflineKeys {
    /** Merkliste-Schluessel: Favoriten, Playlist, Album, Ordner. */
    const val FAVORITES = "fav"
    private const val PLAYLIST = "p:"
    private const val ALBUM = "a:"
    private const val FOLDER = "f:"

    private val TRACK_ID = Regex("t_[0-9a-f]{64}")
    private val STREAM_PATH = Regex("/api/tracks/(t_[0-9a-f]{64})/stream$")

    /** Gueltige Titel-ID des Servers (nur diese werden heruntergeladen). */
    fun isTrackId(id: String): Boolean = TRACK_ID.matches(id)

    fun playlist(id: String) = PLAYLIST + id
    fun album(id: String) = ALBUM + id
    fun folder(path: String) = FOLDER + path

    fun playlistId(key: String): String? = key.takeIf { it.startsWith(PLAYLIST) }?.removePrefix(PLAYLIST)
    fun albumId(key: String): String? = key.takeIf { it.startsWith(ALBUM) }?.removePrefix(ALBUM)
    fun folderPath(key: String): String? = key.takeIf { it.startsWith(FOLDER) }?.removePrefix(FOLDER)

    /** Cache-Schluessel eines Titels – unabhaengig von Serveradresse oder Port. */
    fun cacheKey(trackId: String) = "t:$trackId"

    /** Titel-ID aus einem Stream-Pfad (/api/tracks/<id>/stream, auch hinter einem Pfad-Praefix). */
    fun trackIdFromPath(path: String?): String? = path?.let { STREAM_PATH.find(it)?.groupValues?.get(1) }

    /** Liegt [path] im Ordner [folder] oder darunter? ("" = ganzer Musikordner) */
    fun isInFolder(path: String, folder: String): Boolean {
        val f = folder.trim('/')
        val p = path.trim('/')
        return f.isEmpty() || p == f || p.startsWith("$f/")
    }

    /** Alle IDs, die mindestens eine Merkliste braucht (Reihenfolge der ersten Nennung). */
    fun needed(pins: Collection<List<String>>): LinkedHashSet<String> =
        pins.flatMapTo(LinkedHashSet()) { it }
}
