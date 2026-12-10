package com.boumusic.player.data

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.boumusic.player.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed class DeleteSongResult {
    object Deleted : DeleteSongResult()
    data class RequiresUserConsent(
        val intentSender: IntentSender,
        val song: Song,
        val retryAfterGrant: Boolean
    ) : DeleteSongResult()
    data class Failed(val reason: String) : DeleteSongResult()
}

class MusicRepository(private val context: Context) {

    private val libraryPrefs = context.getSharedPreferences("boumusic_library_prefs", Context.MODE_PRIVATE)

    fun getExcludedFolders(): Set<String> {
        return libraryPrefs.getStringSet("excluded_folders", emptySet()) ?: emptySet()
    }

    fun addExcludedFolder(folderPath: String) {
        val current = getExcludedFolders().toMutableSet()
        current.add(folderPath)
        libraryPrefs.edit().putStringSet("excluded_folders", current).apply()
    }

    fun removeExcludedFolder(folderPath: String) {
        val current = getExcludedFolders().toMutableSet()
        current.remove(folderPath)
        libraryPrefs.edit().putStringSet("excluded_folders", current).apply()
    }

    fun isMessagingIgnored(): Boolean {
        return libraryPrefs.getBoolean("ignore_messaging_audio", true)
    }

    fun setMessagingIgnored(ignore: Boolean) {
        libraryPrefs.edit().putBoolean("ignore_messaging_audio", ignore).apply()
    }

    fun getMinDurationSeconds(): Int {
        return libraryPrefs.getInt("min_duration_seconds", 15)
    }

    fun setMinDurationSeconds(sec: Int) {
        libraryPrefs.edit().putInt("min_duration_seconds", sec).apply()
    }

    suspend fun getLocalSongs(): List<Song> = withContext(Dispatchers.IO) {
        val songList = mutableListOf<Song>()

        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.GENRE
            )
        } else {
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.ALBUM_ID
            )
        }

        val ignoreMessaging = isMessagingIgnored()
        val minDurationMs = (getMinDurationSeconds() * 1000L).coerceAtLeast(3000L)
        val excludedFolders = getExcludedFolders()
        val messagingRegex = Regex("(?i).*(whatsapp|telegram|signal|viber|recordings?|voicenotes?|call_recorders?|notifications?|ringtones?|alarms?).*")

        // Filtrar archivos marcados como música con al menos 3 segundos mínimos a nivel de query MediaStore
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 3000"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

        try {
            val cursor = context.contentResolver.query(
                collection,
                projection,
                selection,
                null,
                sortOrder
            )

            cursor?.use {
                val count = it.count
                if (count > 0 && songList is ArrayList) {
                    songList.ensureCapacity(count)
                }

                val idCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durationCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dataCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                val albumIdCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val genreCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    it.getColumnIndex(MediaStore.Audio.Media.GENRE)
                } else -1

                val albumArtBaseUri = Uri.parse("content://media/external/audio/albumart")
                val mediaExternalUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

                while (it.moveToNext()) {
                    val duration = it.getLong(durationCol)
                    if (duration < minDurationMs) continue

                    val dataPath = it.getString(dataCol) ?: ""
                    if (ignoreMessaging && dataPath.matches(messagingRegex)) continue

                    if (excludedFolders.isNotEmpty()) {
                        val isExcluded = excludedFolders.any { excluded ->
                            dataPath.startsWith(excluded, ignoreCase = true)
                        }
                        if (isExcluded) continue
                    }

                    val id = it.getLong(idCol)
                    val rawTitle = it.getString(titleCol) ?: "Pista desconocida"
                    val rawArtist = it.getString(artistCol) ?: "Artista desconocido"
                    val rawAlbum = it.getString(albumCol) ?: "Álbum desconocido"
                    val albumId = it.getLong(albumIdCol)
                    val rawGenre = if (genreCol != -1) it.getString(genreCol) else null
                    val genre = if (rawGenre.isNullOrBlank() || rawGenre == "<unknown>") "Varios" else rawGenre

                    val contentUri = ContentUris.withAppendedId(mediaExternalUri, id)
                    val albumArtUri = ContentUris.withAppendedId(albumArtBaseUri, albumId)

                    val artist = if (rawArtist == "<unknown>" || rawArtist.isBlank()) "Artista desconocido" else rawArtist
                    val album = if (rawAlbum == "<unknown>" || rawAlbum.isBlank()) "Álbum desconocido" else rawAlbum

                    songList.add(
                        Song(
                            id = id,
                            title = rawTitle.ifBlank { "Pista desconocida" },
                            artist = artist,
                            album = album,
                            duration = duration,
                            contentUri = contentUri,
                            albumArtUri = albumArtUri,
                            dataPath = dataPath,
                            genre = genre
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        com.boumusic.player.audio.AndroidTagEditor.applyOverrides(context, songList)
    }

    suspend fun deleteLocalSong(song: Song): DeleteSongResult = withContext(Dispatchers.IO) {
        try {
            val rowsDeleted = context.contentResolver.delete(song.contentUri, null, null)
            if (rowsDeleted > 0) {
                if (song.dataPath.isNotBlank()) {
                    runCatching {
                        val file = File(song.dataPath)
                        if (file.exists()) file.delete()
                    }
                }
                return@withContext DeleteSongResult.Deleted
            }

            // En Android 11+ (API 30+), si el archivo pertenece a otra app, delete() puede devolver 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mediaStoreUriExists(song.contentUri)) {
                val pendingIntent = MediaStore.createDeleteRequest(
                    context.contentResolver,
                    listOf(song.contentUri)
                )
                return@withContext DeleteSongResult.RequiresUserConsent(
                    intentSender = pendingIntent.intentSender,
                    song = song,
                    retryAfterGrant = false
                )
            }

            // Intento directo por ruta de archivo (Android 7-10 o archivos fuera de MediaStore)
            if (song.dataPath.isNotBlank()) {
                val file = File(song.dataPath)
                if (!file.exists() || file.delete()) {
                    return@withContext DeleteSongResult.Deleted
                }
                return@withContext DeleteSongResult.Failed("No se tienen permisos para borrar este archivo")
            }

            DeleteSongResult.Deleted
        } catch (se: SecurityException) {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    try {
                        val pendingIntent = MediaStore.createDeleteRequest(
                            context.contentResolver,
                            listOf(song.contentUri)
                        )
                        DeleteSongResult.RequiresUserConsent(
                            intentSender = pendingIntent.intentSender,
                            song = song,
                            retryAfterGrant = false
                        )
                    } catch (e: Exception) {
                        DeleteSongResult.Failed(e.localizedMessage ?: "No se pudo solicitar permiso de borrado")
                    }
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && se is RecoverableSecurityException -> {
                    DeleteSongResult.RequiresUserConsent(
                        intentSender = se.userAction.actionIntent.intentSender,
                        song = song,
                        retryAfterGrant = true
                    )
                }
                else -> {
                    if (song.dataPath.isNotBlank()) {
                        val file = File(song.dataPath)
                        if (file.exists() && file.delete()) {
                            return@withContext DeleteSongResult.Deleted
                        }
                    }
                    DeleteSongResult.Failed(se.localizedMessage ?: "Permiso denegado para borrar el archivo")
                }
            }
        } catch (e: Exception) {
            DeleteSongResult.Failed(e.localizedMessage ?: "Error al borrar el archivo")
        }
    }

    suspend fun finalizeLocalSongDeletionAfterGrant(song: Song): Boolean = withContext(Dispatchers.IO) {
        try {
            val rowsDeleted = context.contentResolver.delete(song.contentUri, null, null)
            if (rowsDeleted > 0) {
                if (song.dataPath.isNotBlank()) {
                    runCatching {
                        val file = File(song.dataPath)
                        if (file.exists()) file.delete()
                    }
                }
                true
            } else if (song.dataPath.isNotBlank()) {
                val file = File(song.dataPath)
                !file.exists() || file.delete()
            } else {
                !mediaStoreUriExists(song.contentUri)
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun mediaStoreUriExists(uri: Uri): Boolean {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Audio.Media._ID),
                null,
                null,
                null
            )?.use { it.count > 0 } ?: false
        } catch (_: Exception) {
            false
        }
    }
}
