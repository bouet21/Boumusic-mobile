package com.boumusic.player.data

import android.content.Context
import android.net.Uri
import com.boumusic.player.ftp.FtpManager
import com.boumusic.player.model.FtpConfig
import com.boumusic.player.model.FtpItem
import com.boumusic.player.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class OfflineTrackEntry(
    val key: String,
    val host: String,
    val serverName: String,
    val remotePath: String,
    val title: String,
    val artist: String,
    val album: String,
    val localFilePath: String,
    val sizeBytes: Long,
    val syncedAt: Long
) {
    fun toSong(): Song {
        val file = File(localFilePath)
        return Song(
            id = (remotePath + host).hashCode().toLong(),
            title = title,
            artist = artist,
            album = album,
            duration = 0L,
            contentUri = Uri.fromFile(file),
            albumArtUri = null,
            dataPath = file.absolutePath,
            isFtp = false,
            ftpPath = remotePath,
            ftpServerHost = host,
            genre = "Offline"
        )
    }
}

/**
 * Gestor de Modo Offline para servidores remotos (SMB / FTP / FTPS / WebDAV / Subsonic).
 * Permite guardar pistas o carpetas completas en el almacenamiento interno de la app
 * para reproducirlas sin conexión Wi-Fi/datos.
 */
class OfflineSyncManager(private val context: Context) {

    private val offlineDir = File(context.filesDir, "offline_music").apply { if (!exists()) mkdirs() }
    private val indexFile = File(context.filesDir, "offline_index.json")

    private val _offlineTracks = MutableStateFlow<List<OfflineTrackEntry>>(emptyList())
    val offlineTracks: StateFlow<List<OfflineTrackEntry>> = _offlineTracks.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _syncStatus = MutableStateFlow<String?>(null)
    val syncStatus: StateFlow<String?> = _syncStatus.asStateFlow()

    init {
        loadIndex()
    }

    fun buildKey(host: String, remotePath: String): String =
        "${host.trim().lowercase()}|${remotePath.trim()}"

    fun getLocalFileIfSynced(host: String, remotePath: String): File? {
        val key = buildKey(host, remotePath)
        val entry = _offlineTracks.value.firstOrNull { it.key == key } ?: return null
        val f = File(entry.localFilePath)
        return if (f.exists() && f.length() > 256) f else null
    }

    fun isSynced(host: String, remotePath: String): Boolean =
        getLocalFileIfSynced(host, remotePath) != null

    suspend fun syncSingleItem(
        config: FtpConfig,
        item: FtpItem,
        ftpManager: FtpManager
    ): Result<OfflineTrackEntry> = withContext(Dispatchers.IO) {
        if (!item.isAudio) return@withContext Result.failure(Exception("No es un archivo de audio"))
        _isSyncing.value = true
        _syncStatus.value = "Guardando offline: ${item.name}..."
        try {
            val res = syncInternal(config, item, ftpManager)
            _syncStatus.value = if (res.isSuccess) "Guardado offline: ${item.name}" else "Error offline: ${res.exceptionOrNull()?.message}"
            res
        } finally {
            _isSyncing.value = false
        }
    }

    suspend fun syncFolderItems(
        config: FtpConfig,
        items: List<FtpItem>,
        ftpManager: FtpManager
    ): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val audios = items.filter { it.isAudio }
        if (audios.isEmpty()) return@withContext 0 to 0
        _isSyncing.value = true
        var ok = 0
        var fail = 0
        try {
            audios.forEachIndexed { idx, item ->
                _syncStatus.value = "Offline (${idx + 1}/${audios.size}): ${item.name}"
                if (isSynced(config.host, item.path)) {
                    ok++
                } else {
                    val res = syncInternal(config, item, ftpManager)
                    if (res.isSuccess) ok++ else fail++
                }
            }
            _syncStatus.value = "Modo Offline listo: $ok guardadas" + if (fail > 0) " ($fail fallaron)" else ""
        } finally {
            _isSyncing.value = false
        }
        ok to fail
    }

    private suspend fun syncInternal(
        config: FtpConfig,
        item: FtpItem,
        ftpManager: FtpManager
    ): Result<OfflineTrackEntry> {
        val key = buildKey(config.host, item.path)
        val ext = item.name.substringAfterLast('.', "mp3").lowercase().take(6)
        val safeHash = key.hashCode().toUInt().toString(16)
        val destFile = File(offlineDir, "off_${safeHash}.$ext")

        val downloadRes = ftpManager.downloadSong(item.path, destFile) {}
        if (downloadRes.isFailure || !destFile.exists() || destFile.length() < 256) {
            try { destFile.delete() } catch (_: Exception) {}
            return Result.failure(downloadRes.exceptionOrNull() ?: Exception("Descarga incompleta"))
        }

        val entry = OfflineTrackEntry(
            key = key,
            host = config.host,
            serverName = config.name.ifBlank { config.host },
            remotePath = item.path,
            title = item.name.substringBeforeLast('.'),
            artist = config.name.ifBlank { config.host },
            album = item.path.substringBeforeLast('/').ifBlank { "/" },
            localFilePath = destFile.absolutePath,
            sizeBytes = destFile.length(),
            syncedAt = System.currentTimeMillis()
        )

        val updated = _offlineTracks.value.filterNot { it.key == key } + entry
        _offlineTracks.value = updated
        saveIndex(updated)
        return Result.success(entry)
    }

    fun deleteOfflineTrack(key: String) {
        val target = _offlineTracks.value.firstOrNull { it.key == key }
        if (target != null) {
            try { File(target.localFilePath).delete() } catch (_: Exception) {}
        }
        val updated = _offlineTracks.value.filterNot { it.key == key }
        _offlineTracks.value = updated
        saveIndex(updated)
    }

    fun clearAllOffline() {
        _offlineTracks.value.forEach {
            try { File(it.localFilePath).delete() } catch (_: Exception) {}
        }
        _offlineTracks.value = emptyList()
        saveIndex(emptyList())
        _syncStatus.value = "Caché offline vaciada"
    }

    fun totalSizeMb(): Double {
        val bytes = _offlineTracks.value.sumOf { it.sizeBytes }
        return bytes / (1024.0 * 1024.0)
    }

    private fun loadIndex() {
        if (!indexFile.exists()) return
        try {
            val arr = JSONArray(indexFile.readText(Charsets.UTF_8))
            val list = mutableListOf<OfflineTrackEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val localPath = o.optString("localFilePath", "")
                val f = File(localPath)
                if (!f.exists() || f.length() < 256) continue
                list.add(
                    OfflineTrackEntry(
                        key = o.optString("key"),
                        host = o.optString("host"),
                        serverName = o.optString("serverName"),
                        remotePath = o.optString("remotePath"),
                        title = o.optString("title"),
                        artist = o.optString("artist"),
                        album = o.optString("album"),
                        localFilePath = localPath,
                        sizeBytes = f.length(),
                        syncedAt = o.optLong("syncedAt", 0L)
                    )
                )
            }
            _offlineTracks.value = list
        } catch (_: Exception) {}
    }

    private fun saveIndex(list: List<OfflineTrackEntry>) {
        try {
            val arr = JSONArray()
            for (e in list) {
                arr.put(
                    JSONObject().apply {
                        put("key", e.key)
                        put("host", e.host)
                        put("serverName", e.serverName)
                        put("remotePath", e.remotePath)
                        put("title", e.title)
                        put("artist", e.artist)
                        put("album", e.album)
                        put("localFilePath", e.localFilePath)
                        put("sizeBytes", e.sizeBytes)
                        put("syncedAt", e.syncedAt)
                    }
                )
            }
            indexFile.writeText(arr.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }
}
