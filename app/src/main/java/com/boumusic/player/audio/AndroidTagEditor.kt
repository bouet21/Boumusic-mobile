package com.boumusic.player.audio

import android.content.Context
import android.net.Uri
import com.boumusic.player.downloader.SpotifyEmbedResolver
import com.boumusic.player.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class OnlineMetadataSuggestion(
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String?
)

data class CustomTagOverride(
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val customCoverPath: String? = null
)

/**
 * Editor nativo de metadatos y carátulas HD para Android (API 24–37):
 * - Escritor puro en Kotlin de encabezados ID3v2.3 (TIT2, TPE1, TALB, TCON + APIC JPEG) para MP3 sin recodificar audio.
 * - Almacén persistente de metadatos y carátulas HD locales para que cualquier pista (MP3/M4A/FLAC) muestre los cambios
 *   al instante incluso con las restricciones de Scoped Storage de Android 10–17.
 */
object AndroidTagEditor {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun searchOnlineSuggestions(query: String): List<OnlineMetadataSuggestion> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        try {
            SpotifyEmbedResolver.resolve(query, limit = 8).map {
                OnlineMetadataSuggestion(
                    title = it.title,
                    artist = it.artist,
                    album = it.album,
                    coverUrl = it.coverUrl
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun downloadCoverBytes(url: String): ByteArray? = withContext(Dispatchers.IO) {
        if (url.isBlank() || !url.startsWith("http")) return@withContext null
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful || resp.body == null) return@withContext null
                val bytes = resp.body!!.bytes()
                if (bytes.size > 256) bytes else null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Escribe etiquetas ID3v2.3 (UTF-16 + carátula APIC JPEG) directamente al inicio de un archivo MP3
     * preservando íntegramente todos los frames de audio sin recodificación.
     */
    fun writeId3v23Tag(
        mp3File: File,
        title: String,
        artist: String,
        album: String,
        genre: String = "",
        coverJpegBytes: ByteArray? = null
    ): Boolean {
        if (!mp3File.exists() || mp3File.length() < 16) return false
        return try {
            val raw = mp3File.readBytes()
            val audioStart = findId3v2EndOffset(raw)
            val tagHeader = buildId3v23Header(title, artist, album, genre, coverJpegBytes)

            val temp = File(mp3File.parentFile ?: mp3File.absoluteFile.parentFile, "${mp3File.name}.id3tmp")
            FileOutputStream(temp).use { out ->
                out.write(tagHeader)
                out.write(raw, audioStart, raw.size - audioStart)
            }
            if (temp.length() > tagHeader.size) {
                temp.copyTo(mp3File, overwrite = true)
                temp.delete()
                true
            } else {
                temp.delete()
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    internal fun findId3v2EndOffset(bytes: ByteArray): Int {
        if (bytes.size < 10) return 0
        if (bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) {
            val size = ((bytes[6].toInt() and 0x7F) shl 21) or
                ((bytes[7].toInt() and 0x7F) shl 14) or
                ((bytes[8].toInt() and 0x7F) shl 7) or
                (bytes[9].toInt() and 0x7F)
            val end = 10 + size
            if (end in 10..bytes.size) return end
        }
        return 0
    }

    internal fun buildId3v23Header(
        title: String,
        artist: String,
        album: String,
        genre: String,
        coverJpegBytes: ByteArray?
    ): ByteArray {
        val frames = ByteArrayOutputStream()
        if (title.isNotBlank()) frames.write(buildTextFrame("TIT2", title))
        if (artist.isNotBlank()) frames.write(buildTextFrame("TPE1", artist))
        if (album.isNotBlank()) frames.write(buildTextFrame("TALB", album))
        if (genre.isNotBlank()) frames.write(buildTextFrame("TCON", genre))
        if (coverJpegBytes != null && coverJpegBytes.size > 256) {
            frames.write(buildApicFrame(coverJpegBytes))
        }

        val payload = frames.toByteArray()
        val size = payload.size
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            3, 0, // ID3v2.3.0
            0,    // flags
            ((size shr 21) and 0x7F).toByte(),
            ((size shr 14) and 0x7F).toByte(),
            ((size shr 7) and 0x7F).toByte(),
            (size and 0x7F).toByte()
        )
        return header + payload
    }

    private fun buildTextFrame(frameId: String, text: String): ByteArray {
        val utf16 = text.toByteArray(Charsets.UTF_16LE)
        val content = ByteArray(3 + utf16.size)
        content[0] = 0x01 // UTF-16 with BOM
        content[1] = 0xFF.toByte()
        content[2] = 0xFE.toByte()
        System.arraycopy(utf16, 0, content, 3, utf16.size)
        return wrapFrame(frameId, content)
    }

    private fun buildApicFrame(jpegBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x00) // ISO-8859-1 encoding
        out.write("image/jpeg".toByteArray(Charsets.ISO_8859_1))
        out.write(0x00) // null terminator mime
        out.write(0x03) // Cover (front)
        out.write(0x00) // empty description null terminator
        out.write(jpegBytes)
        return wrapFrame("APIC", out.toByteArray())
    }

    private fun wrapFrame(frameId: String, content: ByteArray): ByteArray {
        val len = content.size
        val header = ByteArray(10)
        val idBytes = frameId.toByteArray(Charsets.ISO_8859_1)
        System.arraycopy(idBytes, 0, header, 0, 4)
        header[4] = ((len shr 24) and 0xFF).toByte()
        header[5] = ((len shr 16) and 0xFF).toByte()
        header[6] = ((len shr 8) and 0xFF).toByte()
        header[7] = (len and 0xFF).toByte()
        header[8] = 0
        header[9] = 0
        return header + content
    }

    private fun overridesFile(context: Context): File = File(context.filesDir, "custom_tags.json")
    private fun downloadCoversFile(context: Context): File = File(context.filesDir, "download_covers.json")
    private fun coversDir(context: Context): File = File(context.filesDir, "custom_covers").apply { if (!exists()) mkdirs() }

    /**
     * Guarda una carátula HD asociada al nombre de archivo (para pistas .m4a/.mp3 descargadas).
     */
    fun saveCoverForDownloadedFile(context: Context, fileName: String, coverJpegBytes: ByteArray) {
        if (fileName.isBlank() || coverJpegBytes.size <= 256) return
        try {
            val key = fileName.substringBeforeLast('.').lowercase().trim()
            val coverFile = File(coversDir(context), "dl_${key.hashCode().toUInt().toString(16)}.jpg")
            coverFile.writeBytes(coverJpegBytes)
            val f = downloadCoversFile(context)
            val json = if (f.exists()) JSONObject(f.readText(Charsets.UTF_8)) else JSONObject()
            json.put(key, coverFile.absolutePath)
            f.writeText(json.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    private fun loadDownloadedCovers(context: Context): Map<String, String> {
        val f = downloadCoversFile(context)
        if (!f.exists()) return emptyMap()
        return try {
            val json = JSONObject(f.readText(Charsets.UTF_8))
            val out = mutableMapOf<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val p = json.optString(k, "")
                if (p.isNotBlank() && File(p).exists()) out[k] = p
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun loadOverrides(context: Context): Map<Long, CustomTagOverride> {
        val file = overridesFile(context)
        if (!file.exists()) return emptyMap()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val map = mutableMapOf<Long, CustomTagOverride>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("songId", -1L)
                if (id == -1L) continue
                map[id] = CustomTagOverride(
                    songId = id,
                    title = o.optString("title", ""),
                    artist = o.optString("artist", ""),
                    album = o.optString("album", ""),
                    genre = o.optString("genre", "Varios"),
                    customCoverPath = o.optString("customCoverPath", "").takeIf { it.isNotBlank() && File(it).exists() }
                )
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun saveOverrides(context: Context, map: Map<Long, CustomTagOverride>) {
        try {
            val arr = JSONArray()
            for (v in map.values) {
                arr.put(
                    JSONObject().apply {
                        put("songId", v.songId)
                        put("title", v.title)
                        put("artist", v.artist)
                        put("album", v.album)
                        put("genre", v.genre)
                        put("customCoverPath", v.customCoverPath ?: "")
                    }
                )
            }
            overridesFile(context).writeText(arr.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    fun applyOverrides(context: Context, songs: List<Song>): List<Song> {
        val map = loadOverrides(context)
        val dlCovers = loadDownloadedCovers(context)
        if (map.isEmpty() && dlCovers.isEmpty()) return songs
        return songs.map { s ->
            val ov = map[s.id]
            val dlCoverPath = if (ov?.customCoverPath == null && s.dataPath.isNotBlank()) {
                val baseKey = File(s.dataPath).nameWithoutExtension.lowercase().trim()
                dlCovers[baseKey]
            } else null

            if (ov == null && dlCoverPath == null) return@map s
            s.copy(
                title = ov?.title?.ifBlank { s.title } ?: s.title,
                artist = ov?.artist?.ifBlank { s.artist } ?: s.artist,
                album = ov?.album?.ifBlank { s.album } ?: s.album,
                genre = ov?.genre?.ifBlank { s.genre } ?: s.genre,
                albumArtUri = (ov?.customCoverPath ?: dlCoverPath)?.let { Uri.fromFile(File(it)) } ?: s.albumArtUri
            )
        }
    }

    suspend fun saveSongTags(
        context: Context,
        song: Song,
        newTitle: String,
        newArtist: String,
        newAlbum: String,
        newGenre: String,
        coverUrl: String? = null,
        localCoverUri: Uri? = null
    ): Result<Song> = withContext(Dispatchers.IO) {
        try {
            val cleanTitle = newTitle.trim().ifBlank { song.title }
            val cleanArtist = newArtist.trim().ifBlank { song.artist }
            val cleanAlbum = newAlbum.trim().ifBlank { song.album }
            val cleanGenre = newGenre.trim().ifBlank { song.genre.ifBlank { "Varios" } }

            var coverBytes: ByteArray? = null
            if (localCoverUri != null) {
                coverBytes = context.contentResolver.openInputStream(localCoverUri)?.use { it.readBytes() }
            } else if (!coverUrl.isNullOrBlank()) {
                coverBytes = downloadCoverBytes(coverUrl)
            }

            var savedCoverPath: String? = null
            if (coverBytes != null && coverBytes.size > 256) {
                val dest = File(coversDir(context), "cover_${song.id}_${System.currentTimeMillis()}.jpg")
                dest.writeBytes(coverBytes)
                savedCoverPath = dest.absolutePath
            }

            // Si es un MP3 local accesible en disco, incrustar etiquetas ID3v2.3 + APIC directamente
            if (!song.isFtp && song.dataPath.endsWith(".mp3", ignoreCase = true)) {
                val f = File(song.dataPath)
                if (f.exists() && f.canWrite()) {
                    writeId3v23Tag(f, cleanTitle, cleanArtist, cleanAlbum, cleanGenre, coverBytes)
                }
            }

            // Persistir override en Boumusic para visualización inmediata (incluyendo Scoped Storage y M4A)
            val existing = loadOverrides(context).toMutableMap()
            val prevCover = existing[song.id]?.customCoverPath
            val finalCoverPath = savedCoverPath ?: prevCover
            existing[song.id] = CustomTagOverride(
                songId = song.id,
                title = cleanTitle,
                artist = cleanArtist,
                album = cleanAlbum,
                genre = cleanGenre,
                customCoverPath = finalCoverPath
            )
            saveOverrides(context, existing)

            val updatedSong = song.copy(
                title = cleanTitle,
                artist = cleanArtist,
                album = cleanAlbum,
                genre = cleanGenre,
                albumArtUri = finalCoverPath?.let { Uri.fromFile(File(it)) } ?: song.albumArtUri
            )
            Result.success(updatedSong)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
