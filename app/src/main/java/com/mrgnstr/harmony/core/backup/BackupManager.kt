package com.mrgnstr.harmony.core.backup

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.room.withTransaction
import com.mrgnstr.harmony.core.data.ArtistImageStore
import com.mrgnstr.harmony.core.data.PlaylistCoverStore
import com.mrgnstr.harmony.core.database.BackupDao
import com.mrgnstr.harmony.core.database.FavouriteAlbumEntity
import com.mrgnstr.harmony.core.database.FavouriteArtistEntity
import com.mrgnstr.harmony.core.database.FavouriteSongEntity
import com.mrgnstr.harmony.core.database.HarmonyDatabase
import com.mrgnstr.harmony.core.database.PlayCountEntity
import com.mrgnstr.harmony.core.database.PlaylistEntity
import com.mrgnstr.harmony.core.database.PlaylistSongEntity
import com.mrgnstr.harmony.core.database.TempoEntity
import com.mrgnstr.harmony.core.datastore.SettingsStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What a backup file holds (the same numbers on export and import); "missing" counts items whose song is not in this device's library (yet). */
data class BackupReport(
    val favouriteSongs: Int = 0,
    val favouriteAlbums: Int = 0,
    val favouriteArtists: Int = 0,
    val playlists: Int = 0,
    val playCounts: Int = 0,
    val tempos: Int = 0,
    val settings: Int = 0,
    val images: Int = 0,
    val missing: Int = 0,
    val skippedPlaylists: Int = 0,
)

/**
 * Everything the user made, in one zip (`.harmonybackup`): local favourites, local playlists with their covers, play counts, custom
 * artist images, settings and the analysed tempo and beat maps. Not logins, downloads or the server's own data (it syncs those again).
 *
 * Songs are written as title, artist, album and length, because MediaStore ids differ on another device; an import looks them up in
 * the current library, so it belongs after the first scan. Importing adds to what is there: nothing is deleted, existing favourites
 * and playlists with the same name stay, a tempo is only replaced by a newer analysis, and settings are overwritten.
 */
@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: HarmonyDatabase,
    private val dao: BackupDao,
    private val settings: SettingsStore,
    private val artistImages: ArtistImageStore,
    private val playlistCovers: PlaylistCoverStore,
) {
    suspend fun export(uri: Uri): BackupReport = withContext(Dispatchers.IO) {
        val songs = dao.identities()
        val byId = songs.associateBy { it.id }
        fun ref(id: Long): JSONArray? = byId[id]?.let { JSONArray().put(it.title).put(it.artist).put(it.album).put(it.durationMs) }
        var missing = 0
        val files = ArrayList<Pair<String, File>>()

        val favSongs = JSONArray()
        dao.favouriteSongs().forEach { f -> ref(f.songId)?.let { favSongs.put(JSONObject().put("s", it).put("at", f.addedAtMs)) } ?: missing++ }
        val albumArtist = HashMap<Pair<Long, String>, String>()
        for (s in songs) albumArtist.putIfAbsent(s.albumId to s.album, SongMatcher.albumArtistOf(s))
        val favAlbums = JSONArray()
        dao.favouriteAlbums().forEach { a ->
            albumArtist[a.albumId to a.title]?.let { favAlbums.put(JSONObject().put("title", a.title).put("artist", it).put("at", a.addedAtMs)) } ?: missing++
        }
        val favArtists = JSONArray()
        dao.favouriteArtists().forEach { favArtists.put(JSONObject().put("name", it.name).put("at", it.addedAtMs)) }

        val playlists = JSONArray()
        dao.localPlaylists().forEachIndexed { i, p ->
            val items = JSONArray()
            dao.playlistSongs(p.id).forEach { e -> ref(e.songId)?.let { items.put(JSONObject().put("s", it).put("at", e.addedAtMs)) } ?: missing++ }
            val o = JSONObject().put("name", p.name).put("comment", p.comment ?: JSONObject.NULL)
                .put("created", p.createdAtMs).put("updated", p.updatedAtMs).put("songs", items)
            p.coverPath?.let { File(it) }?.takeIf { it.isFile }?.let { f ->
                val name = "files/playlist_covers/$i.jpg"
                files += name to f
                o.put("cover", name)
            }
            playlists.put(o)
        }
        val counts = JSONArray()
        dao.playCounts().forEach { c -> ref(c.songId)?.let { counts.put(JSONObject().put("s", it).put("n", c.count).put("at", c.lastPlayedMs)) } }

        val prefs = JSONArray()
        val dumped = settings.dumpAll()
        dumped.forEach { (name, type, v) ->
            prefs.put(JSONObject().put("k", name).put("t", type).put("v", if (v is Set<*>) JSONArray(v.toList()) else v))
        }

        for ((dir, folder) in listOf("artist_images" to artistImages.photoDir, "artist_logos" to artistImages.logosDir)) {
            folder.listFiles().orEmpty().filter { it.isFile }.forEach { files += "files/$dir/${it.name}" to it }
        }

        var tempos = 0
        context.contentResolver.openOutputStream(uri, "wt")!!.buffered().use { raw ->
            ZipOutputStream(raw).use { zip ->
                zip.putNextEntry(ZipEntry("backup.json"))
                zip.write(
                    JSONObject().put("format", FORMAT).put("version", VERSION).put("createdAt", System.currentTimeMillis())
                        .put("favouriteSongs", favSongs).put("favouriteAlbums", favAlbums).put("favouriteArtists", favArtists)
                        .put("playlists", playlists).put("playCounts", counts).put("settings", prefs)
                        .toString().toByteArray(),
                )
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("tempo.jsonl"))
                var offset = 0
                while (true) {
                    val page = dao.tempoPage(PAGE, offset)
                    if (page.isEmpty()) break
                    for (t in page) {
                        val id = byId[t.songId] ?: continue
                        zip.write(
                            JSONObject().put("s", JSONArray().put(id.title).put(id.artist).put(id.album).put(id.durationMs))
                                .put("bpm", t.bpm.toDouble()).put("conf", t.confidence.toDouble()).put("first", t.firstBeatMs)
                                .put("beats", Base64.encodeToString(t.beats, Base64.NO_WRAP))
                                .put("sections", Base64.encodeToString(t.sections, Base64.NO_WRAP))
                                .put("at", t.analyzedAtMs).put("src", t.source).put("ver", t.version)
                                .toString().plus('\n').toByteArray(),
                        )
                        tempos++
                    }
                    offset += PAGE
                }
                zip.closeEntry()
                for ((name, file) in files) {
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        BackupReport(
            favouriteSongs = favSongs.length(), favouriteAlbums = favAlbums.length(), favouriteArtists = favArtists.length(),
            playlists = playlists.length(), playCounts = counts.length(), tempos = tempos, settings = prefs.length(),
            images = files.count { it.first.contains("artist_") }, missing = missing,
        )
    }

    /** @throws IllegalArgumentException if the file is not a Harmony backup (or from a newer version). */
    suspend fun import(uri: Uri): BackupReport = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            // Unpack first (names are flattened, so an entry can never write outside the folder), then apply in one transaction.
            val extracted = HashMap<String, File>()
            var n = 0
            ZipInputStream(context.contentResolver.openInputStream(uri)!!.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) continue
                    val f = File(tmp, "e${n++}")
                    f.outputStream().use { zip.copyTo(it) }
                    extracted[e.name] = f
                }
            }
            val root = extracted["backup.json"]?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
            require(root != null && root.optString("format") == FORMAT) { "This is not a Harmony backup." }
            require(root.optInt("version") <= VERSION) { "This backup was made by a newer version of Harmony." }

            val matcher = SongMatcher(dao.identities())
            fun find(a: JSONArray) = matcher.song(a.getString(0), a.getString(1), a.getString(2), a.getLong(3))
            var missing = 0
            var report = BackupReport()

            db.withTransaction {
                val favSongs = root.optJSONArray("favouriteSongs").objects().mapNotNull { o ->
                    find(o.getJSONArray("s"))?.let { FavouriteSongEntity(it, o.getLong("at")) } ?: run { missing++; null }
                }
                dao.addFavouriteSongs(favSongs)
                val favAlbums = root.optJSONArray("favouriteAlbums").objects().mapNotNull { o ->
                    matcher.albumId(o.getString("title"), o.getString("artist"))?.let { FavouriteAlbumEntity(it, o.getString("title"), o.getLong("at")) } ?: run { missing++; null }
                }
                dao.addFavouriteAlbums(favAlbums)
                val favArtists = root.optJSONArray("favouriteArtists").objects().map { FavouriteArtistEntity(it.getString("name"), it.getLong("at")) }
                dao.addFavouriteArtists(favArtists)

                val existing = dao.localPlaylists().map { it.name.lowercase() }.toMutableSet()
                var skipped = 0
                for (p in root.optJSONArray("playlists").objects()) {
                    val name = p.getString("name")
                    if (!existing.add(name.lowercase())) { skipped++; continue }
                    val cover = p.optString("cover").takeIf { it.isNotEmpty() }?.let { extracted[it] }?.let { src ->
                        playlistCovers.newFile().also { src.copyTo(it, overwrite = true) }.absolutePath
                    }
                    val id = dao.insertPlaylist(
                        PlaylistEntity(
                            name = name, coverPath = cover, createdAtMs = p.getLong("created"), updatedAtMs = p.getLong("updated"),
                            comment = p.optString("comment").takeIf { it.isNotEmpty() && it != "null" },
                        ),
                    )
                    val rows = ArrayList<PlaylistSongEntity>()
                    for (o in p.getJSONArray("songs").objects()) {
                        val song = find(o.getJSONArray("s")) ?: run { missing++; null } ?: continue
                        rows += PlaylistSongEntity(playlistId = id, songId = song, position = rows.size, addedAtMs = o.getLong("at"))
                    }
                    dao.insertPlaylistSongs(rows)
                }

                val have = dao.playCounts().associateBy { it.songId }
                val counts = root.optJSONArray("playCounts").objects().mapNotNull { o ->
                    val id = find(o.getJSONArray("s")) ?: return@mapNotNull null
                    val old = have[id]
                    PlayCountEntity(id, maxOf(o.getInt("n"), old?.count ?: 0), maxOf(o.getLong("at"), old?.lastPlayedMs ?: 0L))
                }
                dao.upsertPlayCounts(counts)

                var tempos = 0 // as many as the file holds, whether or not each needed writing
                extracted["tempo.jsonl"]?.let { file ->
                    val versions = dao.tempoVersions().associate { it.songId to it.version }
                    val batch = ArrayList<TempoEntity>()
                    file.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (line.isBlank()) continue
                            tempos++
                            val o = JSONObject(line)
                            val id = find(o.getJSONArray("s")) ?: continue
                            val ver = o.getInt("ver")
                            if (versions[id]?.let { it >= ver } == true) continue
                            batch += TempoEntity(
                                songId = id, bpm = o.getDouble("bpm").toFloat(), confidence = o.getDouble("conf").toFloat(),
                                firstBeatMs = o.getInt("first"), beats = Base64.decode(o.getString("beats"), Base64.NO_WRAP),
                                sections = Base64.decode(o.getString("sections"), Base64.NO_WRAP),
                                analyzedAtMs = o.getLong("at"), source = o.getString("src"), version = ver,
                            )
                            if (batch.size >= PAGE) { dao.upsertTempo(batch.toList()); batch.clear() }
                        }
                    }
                    if (batch.isNotEmpty()) dao.upsertTempo(batch.toList())
                }
                report = BackupReport(
                    favouriteSongs = root.optJSONArray("favouriteSongs")?.length() ?: 0,
                    favouriteAlbums = root.optJSONArray("favouriteAlbums")?.length() ?: 0,
                    favouriteArtists = favArtists.size,
                    playlists = root.optJSONArray("playlists")?.length() ?: 0,
                    playCounts = root.optJSONArray("playCounts")?.length() ?: 0,
                    tempos = tempos, skippedPlaylists = skipped,
                )
            }

            var images = 0
            for ((dirName, folder) in listOf("artist_images" to artistImages.photoDir, "artist_logos" to artistImages.logosDir)) {
                for ((name, src) in extracted) {
                    if (!name.startsWith("files/$dirName/")) continue
                    val fileName = name.substringAfterLast('/')
                    val key = fileName.substringBefore('-')
                    folder.listFiles().orEmpty().filter { it.name.startsWith("$key-") }.forEach { it.delete() }
                    src.copyTo(File(folder, fileName), overwrite = true)
                    images++
                }
            }
            if (images > 0) artistImages.reload()

            val prefs = root.optJSONArray("settings").objects().mapNotNull { o ->
                val v: Any = when (o.getString("t")) {
                    "b" -> o.getBoolean("v"); "i" -> o.getInt("v"); "l" -> o.getLong("v"); "f" -> o.getDouble("v").toFloat()
                    "s" -> o.getString("v")
                    "ss" -> o.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    else -> return@mapNotNull null
                }
                Triple(o.getString("k"), o.getString("t"), v)
            }
            val applied = settings.restoreAll(prefs)
            report.copy(settings = applied, images = images, missing = missing)
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

    private companion object {
        const val FORMAT = "harmony-backup"
        const val VERSION = 1
        const val PAGE = 300
    }
}
