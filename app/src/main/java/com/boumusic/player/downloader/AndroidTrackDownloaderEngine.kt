package com.boumusic.player.downloader

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.boumusic.player.ftp.FtpManager
import com.boumusic.player.smb.SmbManager
import com.boumusic.player.sync.NetworkDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class AndroidTrackDownloaderEngine(
    private val context: Context,
    private val ftpManager: FtpManager,
    private val smbManager: SmbManager,
    private val pcDevicesProvider: () -> List<NetworkDevice> = { emptyList() }
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val pcCompanionClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val tempDir = File(context.cacheDir, "temp_downloads").apply { if (!exists()) mkdirs() }

    internal fun sanitizeFilename(raw: String): String {
        val cleaned = raw
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ' ')
        return cleaned.take(120).trimEnd('.', ' ').ifBlank { "track_${System.currentTimeMillis()}" }
    }

    suspend fun executeDownload(
        task: DownloadTask,
        embedCoverArt: Boolean = true,
        subfolderName: String? = null,
        onUpdate: (DownloadTask) -> Unit
    ): Result<File?> = withContext(Dispatchers.IO) {
        val track = task.track
        val sanitizedBaseName = sanitizeFilename("${track.title} - ${track.artist}")
        // Carpeta temporal aislada por tarea para evitar colisiones entre descargas paralelas
        val taskTempDir = File(tempDir, task.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")).apply { mkdirs() }

        onUpdate(task.copy(stage = DownloadStage.SEARCHING_STREAM, statusMessage = "Localizando audio de alta fidelidad..."))

        try {
            currentCoroutineContext().ensureActive()

            var downloaded = false
            var tempFile = File(taskTempDir, "$sanitizedBaseName.m4a")

            // 1. Si el enlace ya es un archivo de audio HTTP directo (.mp3 / .m4a)
            if (track.spotifyUrl.startsWith("http") &&
                (track.spotifyUrl.endsWith(".mp3", ignoreCase = true) || track.spotifyUrl.endsWith(".m4a", ignoreCase = true))
            ) {
                val ext = if (track.spotifyUrl.endsWith(".m4a", ignoreCase = true)) "m4a" else "mp3"
                tempFile = File(taskTempDir, "$sanitizedBaseName.$ext")
                onUpdate(task.copy(stage = DownloadStage.DOWNLOADING, statusMessage = "Descargando audio directo...", progress = 0.05f))
                downloaded = downloadStreamToFile(track.spotifyUrl, tempFile) { progress ->
                    onUpdate(
                        task.copy(
                            stage = DownloadStage.DOWNLOADING,
                            progress = 0.05f + (progress * 0.90f),
                            statusMessage = "Descargando: ${(progress * 100).toInt()}%"
                        )
                    )
                }
            }

            // 2. Intentar descargar a través de PC en red local con Boumusic Desktop si está conectado
            if (!downloaded) {
                val pcDevice = pcDevicesProvider().firstOrNull { it.type.equals("PC", ignoreCase = true) }
                if (pcDevice != null) {
                    val pcTemp = File(taskTempDir, "$sanitizedBaseName.mp3")
                    onUpdate(task.copy(stage = DownloadStage.SEARCHING_STREAM, statusMessage = "Conectando con PC (${pcDevice.name})..."))
                    if (tryDownloadViaPcCompanion(pcDevice, track, pcTemp, onUpdate, task)) {
                        tempFile = pcTemp
                        downloaded = true
                    }
                }
            }

            // 3. Motor principal nativo: YouTube InnerTube API directa (VISIONOS + descarga por bloques &range=)
            if (!downloaded) {
                currentCoroutineContext().ensureActive()
                onUpdate(task.copy(stage = DownloadStage.SEARCHING_STREAM, statusMessage = "Buscando pista en YouTube Music..."))

                val isDirectYouTube = track.spotifyUrl.contains("youtube.com", ignoreCase = true) ||
                    track.spotifyUrl.contains("youtu.be", ignoreCase = true) ||
                    track.album == "YouTube" ||
                    track.album == "YouTube Stream"

                val videoId = if (isDirectYouTube) {
                    YouTubeInnerTubeExtractor.extractVideoIdFromUrl(track.spotifyUrl)
                        ?: track.id.takeIf { it.length == 11 }
                        ?: YouTubeInnerTubeExtractor.searchVideoId(track.artist, track.title)
                } else {
                    YouTubeInnerTubeExtractor.searchVideoId(track.artist, track.title)
                }

                if (!videoId.isNullOrBlank()) {
                    currentCoroutineContext().ensureActive()
                    onUpdate(task.copy(stage = DownloadStage.SEARCHING_STREAM, statusMessage = "Obteniendo stream de audio..."))
                    val stream = YouTubeInnerTubeExtractor.resolveAudioStream(videoId)
                    if (stream != null) {
                        tempFile = File(taskTempDir, "$sanitizedBaseName.${stream.extension}")
                        onUpdate(task.copy(stage = DownloadStage.DOWNLOADING, statusMessage = "Descargando audio...", progress = 0.05f))
                        downloaded = YouTubeInnerTubeExtractor.downloadStream(stream, tempFile) { progress ->
                            onUpdate(
                                task.copy(
                                    stage = DownloadStage.DOWNLOADING,
                                    progress = 0.05f + (progress * 0.90f),
                                    statusMessage = "Descargando: ${(progress * 100).toInt()}%"
                                )
                            )
                        }
                    }
                }
            }

            // 4. Fallback secundario: JioSaavn verificado por coincidencia exacta de título + artista
            if (!downloaded) {
                val isDirectYouTube = track.spotifyUrl.contains("youtube.com", ignoreCase = true) ||
                    track.spotifyUrl.contains("youtu.be", ignoreCase = true)
                if (!isDirectYouTube) {
                    currentCoroutineContext().ensureActive()
                    onUpdate(task.copy(stage = DownloadStage.SEARCHING_STREAM, statusMessage = "Probando fuente alternativa..."))
                    val direct = try {
                        HighFidelityAudioResolver.resolveDirectStream(track.artist, track.title)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                    if (direct != null && direct.streamUrl.isNotBlank()) {
                        tempFile = File(taskTempDir, "$sanitizedBaseName.${direct.extension}")
                        onUpdate(task.copy(stage = DownloadStage.DOWNLOADING, statusMessage = "Descargando audio...", progress = 0.05f))
                        downloaded = downloadStreamToFile(direct.streamUrl, tempFile) { progress ->
                            onUpdate(
                                task.copy(
                                    stage = DownloadStage.DOWNLOADING,
                                    progress = 0.05f + (progress * 0.90f),
                                    statusMessage = "Descargando: ${(progress * 100).toInt()}%"
                                )
                            )
                        }
                        if (!downloaded && direct.fallbackUrl.isNotBlank() && direct.fallbackUrl != direct.streamUrl) {
                            downloaded = downloadStreamToFile(direct.fallbackUrl, tempFile) { progress ->
                                onUpdate(
                                    task.copy(
                                        stage = DownloadStage.DOWNLOADING,
                                        progress = 0.05f + (progress * 0.90f),
                                        statusMessage = "Descargando: ${(progress * 100).toInt()}%"
                                    )
                                )
                            }
                        }
                    }
                }
            }

            if (!downloaded || !tempFile.exists() || tempFile.length() < 1024) {
                val err = "No se pudo descargar el audio de esta pista"
                onUpdate(task.copy(stage = DownloadStage.ERROR, error = err, statusMessage = err))
                return@withContext Result.failure(Exception(err))
            }

            currentCoroutineContext().ensureActive()

            // Incrustar metadatos + carátula HD en MP3 y guardar caché de carátula HD para M4A/todos los formatos (#8)
            if (embedCoverArt) {
                val coverBytes = track.coverUrl?.let {
                    onUpdate(task.copy(stage = DownloadStage.CONVERTING, progress = 0.95f, statusMessage = "Descargando carátula HD..."))
                    com.boumusic.player.audio.AndroidTagEditor.downloadCoverBytes(it)
                }
                if (tempFile.extension.equals("mp3", ignoreCase = true)) {
                    com.boumusic.player.audio.AndroidTagEditor.writeId3v23Tag(
                        mp3File = tempFile,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        coverJpegBytes = coverBytes
                    )
                }
                if (coverBytes != null && task.destination.type == DestinationType.LOCAL) {
                    com.boumusic.player.audio.AndroidTagEditor.saveCoverForDownloadedFile(context, tempFile.name, coverBytes)
                }
            }

            onUpdate(task.copy(stage = DownloadStage.CONVERTING, progress = 0.96f, statusMessage = "Guardando archivo..."))

            val safeSubfolder = subfolderName?.let { sanitizeFilename(it).take(60) }?.takeIf { it.isNotBlank() }

            // 5. Destino LOCAL (Almacenamiento del Teléfono)
            if (task.destination.type == DestinationType.LOCAL) {
                val savedFile = saveToLocalMusicStorage(tempFile, track, safeSubfolder)
                val destLabel = if (safeSubfolder != null) "Music/Boumusic/$safeSubfolder" else "Music/Boumusic"
                onUpdate(
                    task.copy(
                        stage = DownloadStage.COMPLETED,
                        progress = 1.0f,
                        statusMessage = "Guardado en $destLabel",
                        outputFile = savedFile
                    )
                )
                return@withContext Result.success(savedFile)
            }

            // 6. Destino REMOTO (SMB, FTP o WebDAV)
            val serverConfig = task.destination.serverConfig
            if (serverConfig == null) {
                val err = "Servidor remoto no configurado"
                onUpdate(task.copy(stage = DownloadStage.ERROR, error = err, statusMessage = err))
                return@withContext Result.failure(Exception(err))
            }
            if (serverConfig.isSubsonic) {
                val err = "Subsonic/Navidrome es de solo lectura y no admite subidas directas"
                onUpdate(task.copy(stage = DownloadStage.ERROR, error = err, statusMessage = err))
                return@withContext Result.failure(Exception(err))
            }

            onUpdate(task.copy(stage = DownloadStage.UPLOADING, progress = 0.97f, statusMessage = "Subiendo a ${serverConfig.name}..."))
            val baseRemoteDir = if (serverConfig.isSmb || serverConfig.isWebDav) {
                task.destination.remoteSubPath
            } else {
                task.destination.remoteSubPath.ifBlank { "/" }
            }
            val remoteDir = if (safeSubfolder != null) {
                if (baseRemoteDir.isBlank() || baseRemoteDir == "/") {
                    if (serverConfig.isSmb) safeSubfolder else "/$safeSubfolder"
                } else {
                    "${baseRemoteDir.trimEnd('/')}/$safeSubfolder"
                }
            } else {
                baseRemoteDir
            }

            val uploadRes = if (serverConfig.isSmb) {
                smbManager.uploadFile(serverConfig, remoteDir, tempFile) { p ->
                    onUpdate(task.copy(stage = DownloadStage.UPLOADING, progress = 0.97f + (p * 0.03f), statusMessage = "Subiendo a SMB: ${(p * 100).toInt()}%"))
                }
            } else {
                val proto = if (serverConfig.isWebDav) "WebDAV" else "FTP"
                ftpManager.uploadSong(serverConfig, remoteDir, tempFile) { p ->
                    onUpdate(task.copy(stage = DownloadStage.UPLOADING, progress = 0.97f + (p * 0.03f), statusMessage = "Subiendo a $proto: ${(p * 100).toInt()}%"))
                }
            }

            if (uploadRes.isSuccess) {
                val shownPath = if (serverConfig.isSmb) "\\\\${serverConfig.host}\\${serverConfig.cleanSmbShare}" else remoteDir.ifBlank { "/" }
                onUpdate(
                    task.copy(
                        stage = DownloadStage.COMPLETED,
                        progress = 1.0f,
                        statusMessage = "Subido con éxito a ${serverConfig.name} ($shownPath)"
                    )
                )
                return@withContext Result.success(null)
            } else {
                val err = "Error al subir a servidor: ${uploadRes.exceptionOrNull()?.message}"
                onUpdate(task.copy(stage = DownloadStage.ERROR, error = err, statusMessage = err))
                return@withContext Result.failure(Exception(err))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val err = "Error en descarga: ${t.message}"
            onUpdate(task.copy(stage = DownloadStage.ERROR, error = err, statusMessage = err))
            return@withContext Result.failure(t)
        } finally {
            try { taskTempDir.deleteRecursively() } catch (_: Exception) {}
        }
    }

    /**
     * Guarda la canción en la carpeta pública Music/Boumusic:
     * - Android 10–17 (API 29+): usa MediaStore con IS_PENDING (compatible con Scoped Storage sin permisos extra).
     * - Android 7–9 (API 24–28): copia directa a Music/Boumusic + MediaScannerConnection.
     */
    private fun saveToLocalMusicStorage(sourceFile: File, track: DownloadTrackItem, subfolder: String? = null): File? {
        val mimeType = when (sourceFile.extension.lowercase()) {
            "m4a", "mp4" -> "audio/mp4"
            "webm" -> "audio/webm"
            "ogg", "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            else -> "audio/mpeg"
        }

        val relativeSubPath = if (!subfolder.isNullOrBlank()) {
            "${Environment.DIRECTORY_MUSIC}/Boumusic/$subfolder"
        } else {
            "${Environment.DIRECTORY_MUSIC}/Boumusic"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, sourceFile.name)
                    put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, relativeSubPath)
                    put(MediaStore.Audio.Media.IS_MUSIC, 1)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                    if (track.title.isNotBlank()) put(MediaStore.Audio.Media.TITLE, track.title)
                    if (track.artist.isNotBlank()) put(MediaStore.Audio.Media.ARTIST, track.artist)
                    if (track.album.isNotBlank()) put(MediaStore.Audio.Media.ALBUM, track.album)
                }
                val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            sourceFile.inputStream().use { inp -> inp.copyTo(out) }
                        } ?: throw Exception("No se pudo abrir flujo de salida MediaStore")

                        val doneValues = ContentValues().apply {
                            put(MediaStore.Audio.Media.IS_PENDING, 0)
                        }
                        resolver.update(uri, doneValues, null, null)
                        val baseDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Boumusic")
                        val targetDir = if (!subfolder.isNullOrBlank()) File(baseDir, subfolder) else baseDir
                        return File(targetDir, sourceFile.name)
                    } catch (e: Exception) {
                        try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                        throw e
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        val baseMusicDir = getTargetMusicDirectory()
        val musicDir = if (!subfolder.isNullOrBlank()) File(baseMusicDir, subfolder) else baseMusicDir
        val targetFile = File(musicDir, sourceFile.name)
        val finalFile = try {
            if (!musicDir.exists()) musicDir.mkdirs()
            sourceFile.copyTo(targetFile, overwrite = true)
            targetFile
        } catch (_: Exception) {
            val appMusic = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
                ?: File(context.filesDir, "Music").apply { mkdirs() }
            val fallbackFile = File(appMusic, sourceFile.name)
            sourceFile.copyTo(fallbackFile, overwrite = true)
            fallbackFile
        }

        MediaScannerConnection.scanFile(
            context,
            arrayOf(finalFile.absolutePath),
            arrayOf(mimeType),
            null
        )
        return finalFile
    }

    private fun getTargetMusicDirectory(): File {
        val pubMusic = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        val boumusicFolder = File(pubMusic, "Boumusic")
        if (boumusicFolder.exists() || boumusicFolder.mkdirs()) {
            return boumusicFolder
        }
        val appMusic = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
        return appMusic ?: File(context.filesDir, "Music").apply { mkdirs() }
    }

    private suspend fun tryDownloadViaPcCompanion(
        pc: NetworkDevice,
        track: DownloadTrackItem,
        destFile: File,
        onUpdate: (DownloadTask) -> Unit,
        task: DownloadTask
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val q = URLEncoder.encode("${track.artist} - ${track.title}", "UTF-8")
            val url = "http://${pc.ip}:${pc.port}/api/download?query=$q"
            val req = Request.Builder().url(url).build()
            pcCompanionClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful && resp.body != null) {
                    val body = resp.body!!
                    val total = body.contentLength()
                    body.byteStream().use { inp ->
                        FileOutputStream(destFile).use { outp ->
                            val buf = ByteArray(32 * 1024)
                            var read: Int
                            var written = 0L
                            while (inp.read(buf).also { read = it } != -1) {
                                currentCoroutineContext().ensureActive()
                                outp.write(buf, 0, read)
                                written += read
                                if (total > 0) {
                                    onUpdate(
                                        task.copy(
                                            stage = DownloadStage.DOWNLOADING,
                                            progress = (written.toFloat() / total) * 0.95f,
                                            statusMessage = "Descargando desde PC: ${(written * 100 / total)}%"
                                        )
                                    )
                                }
                            }
                        }
                    }
                    return@withContext destFile.exists() && destFile.length() > 1024
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {}
        false
    }

    private suspend fun downloadStreamToFile(url: String, destFile: File, onProgress: (Float) -> Unit): Boolean {
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful || resp.body == null) return false
                val body = resp.body!!
                val totalBytes = body.contentLength()
                body.byteStream().use { inStream ->
                    FileOutputStream(destFile).use { outStream ->
                        val buffer = ByteArray(32 * 1024)
                        var bytesRead: Int
                        var totalRead = 0L

                        while (inStream.read(buffer).also { bytesRead = it } != -1) {
                            currentCoroutineContext().ensureActive()
                            outStream.write(buffer, 0, bytesRead)
                            totalRead += bytesRead
                            if (totalBytes > 0) {
                                onProgress(totalRead.toFloat() / totalBytes)
                            }
                        }
                    }
                }
                return destFile.exists() && destFile.length() > 1024
            }
        } catch (ce: CancellationException) {
            try { destFile.delete() } catch (_: Exception) {}
            throw ce
        } catch (e: Exception) {
            e.printStackTrace()
            try { destFile.delete() } catch (_: Exception) {}
            return false
        }
    }
}
