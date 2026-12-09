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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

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

    private val fastClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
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
        onUpdate: (DownloadTask) -> Unit
    ): Result<File?> = withContext(Dispatchers.IO) {
        val track = task.track
        val sanitizedBaseName = sanitizeFilename("${track.title} - ${track.artist}")
        // Carpeta temporal aislada por tarea para evitar colisiones entre descargas paralelas
        val taskTempDir = File(tempDir, task.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")).apply { mkdirs() }

        onUpdate(task.copy(stage = DownloadStage.SEARCHING_STREAM, statusMessage = "Localizando audio de alta fidelidad..."))

        try {
            currentCoroutineContext().ensureActive()

            // 1. Intentar descargar a través de un PC en red local con Boumusic Desktop si está conectado
            val pcDevice = pcDevicesProvider().firstOrNull { it.type.equals("PC", ignoreCase = true) }
            var downloaded = false
            var tempFile = File(taskTempDir, "$sanitizedBaseName.mp3")

            if (pcDevice != null) {
                onUpdate(task.copy(stage = DownloadStage.SEARCHING_STREAM, statusMessage = "Conectando con PC (${pcDevice.name})..."))
                downloaded = tryDownloadViaPcCompanion(pcDevice, track, tempFile, onUpdate, task)
            }

            // 2. Si no hay PC conectado o falló, resolver mediante stream directo web
            if (!downloaded || !tempFile.exists() || tempFile.length() < 1024) {
                currentCoroutineContext().ensureActive()
                onUpdate(task.copy(stage = DownloadStage.SEARCHING_STREAM, statusMessage = "Resolviendo pista de audio..."))
                val resolved = resolveDirectStreamUrl(track)

                if (resolved == null) {
                    val err = "No se pudo obtener el enlace de descarga de la pista"
                    onUpdate(task.copy(stage = DownloadStage.ERROR, error = err, statusMessage = err))
                    return@withContext Result.failure(Exception(err))
                }

                val ext = resolved.extension
                tempFile = File(taskTempDir, "$sanitizedBaseName.$ext")

                onUpdate(task.copy(stage = DownloadStage.DOWNLOADING, statusMessage = "Descargando audio de alta calidad...", progress = 0.05f))
                var success = downloadStreamToFile(resolved.streamUrl, tempFile) { progress ->
                    onUpdate(
                        task.copy(
                            stage = DownloadStage.DOWNLOADING,
                            progress = 0.05f + (progress * 0.90f),
                            statusMessage = "Descargando: ${(progress * 100).toInt()}%"
                        )
                    )
                }

                if (!success && resolved.fallbackUrl.isNotBlank() && resolved.fallbackUrl != resolved.streamUrl) {
                    currentCoroutineContext().ensureActive()
                    success = downloadStreamToFile(resolved.fallbackUrl, tempFile) { progress ->
                        onUpdate(
                            task.copy(
                                stage = DownloadStage.DOWNLOADING,
                                progress = 0.05f + (progress * 0.90f),
                                statusMessage = "Descargando (calidad estándar): ${(progress * 100).toInt()}%"
                            )
                        )
                    }
                }

                if (!success || !tempFile.exists() || tempFile.length() < 1024) {
                    val err = "Error al descargar el archivo de audio"
                    onUpdate(task.copy(stage = DownloadStage.ERROR, error = err, statusMessage = err))
                    return@withContext Result.failure(Exception(err))
                }
            }

            currentCoroutineContext().ensureActive()
            onUpdate(task.copy(stage = DownloadStage.CONVERTING, progress = 0.96f, statusMessage = "Guardando archivo..."))

            // 3. Destino LOCAL (Almacenamiento del Teléfono)
            if (task.destination.type == DestinationType.LOCAL) {
                val savedFile = saveToLocalMusicStorage(tempFile, track)
                onUpdate(
                    task.copy(
                        stage = DownloadStage.COMPLETED,
                        progress = 1.0f,
                        statusMessage = "Guardado en Music/Boumusic",
                        outputFile = savedFile
                    )
                )
                return@withContext Result.success(savedFile)
            }

            // 4. Destino REMOTO (SMB, FTP o WebDAV)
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
            val remoteDir = if (serverConfig.isSmb || serverConfig.isWebDav) {
                task.destination.remoteSubPath
            } else {
                task.destination.remoteSubPath.ifBlank { "/" }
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
    private fun saveToLocalMusicStorage(sourceFile: File, track: DownloadTrackItem): File? {
        val mimeType = when (sourceFile.extension.lowercase()) {
            "m4a", "mp4" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            else -> "audio/mpeg"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, sourceFile.name)
                    put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Boumusic")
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
                        return File(
                            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Boumusic"),
                            sourceFile.name
                        )
                    } catch (e: Exception) {
                        try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                        throw e
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        val musicDir = getTargetMusicDirectory()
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

    private suspend fun resolveDirectStreamUrl(track: DownloadTrackItem): DirectStreamResult? {
        // 1. Si la URL ya es un stream HTTP directo
        if (track.spotifyUrl.startsWith("http") && (track.spotifyUrl.endsWith(".mp3") || track.spotifyUrl.endsWith(".m4a"))) {
            return DirectStreamResult(
                streamUrl = track.spotifyUrl,
                fallbackUrl = track.spotifyUrl,
                title = track.title,
                artist = track.artist,
                album = "",
                coverUrl = "",
                extension = if (track.spotifyUrl.endsWith(".m4a")) "m4a" else "mp3"
            )
        }

        val isDirectYouTube = track.spotifyUrl.contains("youtube.com", ignoreCase = true) ||
            track.spotifyUrl.contains("youtu.be", ignoreCase = true)

        // 2. Stream directo de alta calidad (320kbps / 160kbps) verificando coincidencia exacta (salvo enlace directo YT)
        if (!isDirectYouTube) {
            try {
                currentCoroutineContext().ensureActive()
                val direct = HighFidelityAudioResolver.resolveDirectStream(track.artist, track.title)
                if (direct != null && direct.streamUrl.isNotBlank()) {
                    return direct
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {}
        }

        // 3. Método secundario: Extractor directo con conversión a MP3
        currentCoroutineContext().ensureActive()
        resolveViaLoader(track)?.let { url ->
            return DirectStreamResult(
                streamUrl = url,
                fallbackUrl = url,
                title = track.title,
                artist = track.artist,
                album = "",
                coverUrl = "",
                extension = "mp3"
            )
        }

        // 4. Método terciario: Piped API con timeout corto
        currentCoroutineContext().ensureActive()
        resolveViaPipedInstances(track)?.let { url ->
            return DirectStreamResult(
                streamUrl = url,
                fallbackUrl = url,
                title = track.title,
                artist = track.artist,
                album = "",
                coverUrl = "",
                extension = if (url.contains(".m4a") || url.contains("mime=audio%2Fmp4")) "m4a" else "mp3"
            )
        }

        // 5. Método cuaternario: Invidious API con timeout corto
        currentCoroutineContext().ensureActive()
        resolveViaInvidiousInstances(track)?.let { url ->
            return DirectStreamResult(
                streamUrl = url,
                fallbackUrl = url,
                title = track.title,
                artist = track.artist,
                album = "",
                coverUrl = "",
                extension = if (url.contains(".m4a") || url.contains("mime=audio%2Fmp4")) "m4a" else "mp3"
            )
        }

        return null
    }

    private suspend fun resolveViaLoader(track: DownloadTrackItem): String? {
        val isRealYoutubeUrl = track.spotifyUrl.contains("youtube.com", ignoreCase = true) ||
            track.spotifyUrl.contains("youtu.be", ignoreCase = true) ||
            track.album == "YouTube Stream" ||
            track.album == "YouTube"

        val videoUrl = if (isRealYoutubeUrl) {
            if (track.spotifyUrl.startsWith("http")) track.spotifyUrl else "https://www.youtube.com/watch?v=${track.id}"
        } else {
            val queryClean = "${track.artist} - ${track.title} audio".trim(' ', '-')
            val vid = resolveYouTubeVideoId(queryClean)
                ?: resolveYouTubeVideoId("${track.artist} - ${track.title}")
                ?: resolveYouTubeVideoId("${track.title} ${track.artist}")
            if (vid != null) "https://www.youtube.com/watch?v=$vid" else null
        } ?: return null

        try {
            val encodedYt = URLEncoder.encode(videoUrl, "UTF-8")
            val initUrl = "https://loader.to/ajax/download.php?format=mp3&url=$encodedYt"
            val initReq = Request.Builder()
                .url(initUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Referer", "https://loader.to/")
                .build()

            val progressUrl = fastClient.newCall(initReq).execute().use { initResp ->
                if (!initResp.isSuccessful || initResp.body == null) return null
                JSONObject(initResp.body!!.string()).optString("progress_url", "")
            }
            if (progressUrl.isBlank()) return null

            // Esperar resolución del archivo MP3 (hasta 18 intentos con delay cancelable)
            for (attempt in 0 until 18) {
                delay(1100)
                currentCoroutineContext().ensureActive()
                val progReq = Request.Builder()
                    .url(progressUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .build()
                fastClient.newCall(progReq).execute().use { progResp ->
                    if (progResp.isSuccessful && progResp.body != null) {
                        val pJson = JSONObject(progResp.body!!.string())
                        val downloadUrl = pJson.optString("download_url", "")
                        if (downloadUrl.isNotBlank() && downloadUrl.startsWith("http")) {
                            return downloadUrl
                        }
                        val prog = pJson.optInt("progress", 0)
                        if (prog >= 1000 && downloadUrl.isNotBlank()) {
                            return downloadUrl
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {}
        return null
    }

    private fun resolveYouTubeVideoId(query: String): String? {
        val candidates = listOf(
            query,
            query.replace(" audio", ""),
            query.replace(" audio", " oficial")
        ).distinct()

        for (q in candidates) {
            try {
                val encoded = URLEncoder.encode(q, "UTF-8")
                val sUrl = "https://www.youtube.com/results?search_query=$encoded"
                val req = Request.Builder()
                    .url(sUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
                    .header("Cookie", "SOCS=CAESEwgDEgk2MTQ5Mjc4NjcaAmVzIAEaBgiA_LyaBg; CONSENT=PENDING+999")
                    .build()
                fastClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful && resp.body != null) {
                        val html = resp.body!!.string()
                        val patterns = listOf(
                            Pattern.compile("\"videoId\":\"([a-zA-Z0-9_-]{11})\""),
                            Pattern.compile("/watch\\?v=([a-zA-Z0-9_-]{11})")
                        )
                        for (pattern in patterns) {
                            val matcher = pattern.matcher(html)
                            if (matcher.find()) {
                                val vid = matcher.group(1)
                                if (!vid.isNullOrBlank()) {
                                    return vid
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun resolveViaPipedInstances(track: DownloadTrackItem): String? {
        val query = "${track.artist} ${track.title} audio"
        val queryEncoded = URLEncoder.encode(query, "UTF-8")
        val endpoints = listOf(
            "https://cf.piped.video",
            "https://piped.video",
            "https://pipedapi.tokhmi.xyz"
        )

        for (ep in endpoints) {
            try {
                val sUrl = "$ep/search?q=$queryEncoded"
                val sReq = Request.Builder().url(sUrl).build()
                val videoId = fastClient.newCall(sReq).execute().use { sResp ->
                    if (!sResp.isSuccessful || sResp.body == null) return@use ""
                    val items = JSONObject(sResp.body!!.string()).optJSONArray("items")
                    if (items != null && items.length() > 0) {
                        val vUrl = items.getJSONObject(0).optString("url", "")
                        if (vUrl.contains("v=")) vUrl.substringAfter("v=") else vUrl.substringAfterLast("/")
                    } else ""
                }

                if (videoId.isNotBlank()) {
                    val streamReq = Request.Builder().url("$ep/streams/$videoId").build()
                    val directUrl = fastClient.newCall(streamReq).execute().use { streamResp ->
                        if (!streamResp.isSuccessful || streamResp.body == null) return@use ""
                        val audioStreams = JSONObject(streamResp.body!!.string()).optJSONArray("audioStreams")
                        if (audioStreams != null && audioStreams.length() > 0) {
                            audioStreams.getJSONObject(0).optString("url", "")
                        } else ""
                    }
                    if (directUrl.isNotBlank()) return directUrl
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun resolveViaInvidiousInstances(track: DownloadTrackItem): String? {
        val query = "${track.artist} ${track.title}"
        val queryEncoded = URLEncoder.encode(query, "UTF-8")
        val instances = listOf(
            "https://yewtu.be",
            "https://invidious.nerdvpn.de",
            "https://inv.nadeko.net"
        )

        for (inst in instances) {
            try {
                val sUrl = "$inst/api/v1/search?q=$queryEncoded&type=video"
                val sReq = Request.Builder().url(sUrl).build()
                val vid = fastClient.newCall(sReq).execute().use { sResp ->
                    if (!sResp.isSuccessful || sResp.body == null) return@use ""
                    val arr = org.json.JSONArray(sResp.body!!.string())
                    if (arr.length() > 0) arr.getJSONObject(0).optString("videoId", "") else ""
                }

                if (vid.isNotBlank()) {
                    val vReq = Request.Builder().url("$inst/api/v1/videos/$vid").build()
                    val audioUrl = fastClient.newCall(vReq).execute().use { vResp ->
                        if (!vResp.isSuccessful || vResp.body == null) return@use ""
                        val adaptive = JSONObject(vResp.body!!.string()).optJSONArray("adaptiveFormats")
                        if (adaptive != null) {
                            for (i in 0 until adaptive.length()) {
                                val fmt = adaptive.getJSONObject(i)
                                if (fmt.optString("type", "").contains("audio")) {
                                    val u = fmt.optString("url", "")
                                    if (u.isNotBlank()) return@use u
                                }
                            }
                        }
                        ""
                    }
                    if (audioUrl.isNotBlank()) return audioUrl
                }
            } catch (_: Exception) {}
        }
        return null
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
