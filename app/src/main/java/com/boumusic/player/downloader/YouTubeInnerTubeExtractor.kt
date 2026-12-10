package com.boumusic.player.downloader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

data class InnerTubeAudioStream(
    val url: String,
    val userAgent: String,
    val contentLength: Long,
    val extension: String
)

/**
 * Extractor directo de audio desde YouTube InnerTube API (sin webs de terceros ni binarios externos).
 * Usa búsqueda en YouTube Music (WEB_REMIX) / YouTube (WEB), cliente VISIONOS con visitorData
 * y descarga por bloques &range= para máxima velocidad sin throttling.
 */
object YouTubeInnerTubeExtractor {

    private const val VISIONOS_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val VIDEO_ID_REGEX = Pattern.compile("\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")
    private val URL_VIDEO_ID_REGEX = Pattern.compile(
        "(?:v=|youtu\\.be/|shorts/|embed/)([A-Za-z0-9_-]{11})",
        Pattern.CASE_INSENSITIVE
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @Volatile
    private var cachedVisitorData: String? = null

    @Volatile
    private var visitorDataFetchedAt: Long = 0L

    private fun stripAccents(input: String): String {
        return Normalizer.normalize(input, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .trim()
    }

    internal fun extractVideoIdFromUrl(url: String): String? {
        val m = URL_VIDEO_ID_REGEX.matcher(url)
        return if (m.find()) m.group(1) else null
    }

    private fun getVisitorData(forceRefresh: Boolean = false): String? {
        val now = System.currentTimeMillis()
        val current = cachedVisitorData
        if (!forceRefresh && !current.isNullOrBlank() && (now - visitorDataFetchedAt) < 10 * 60 * 1000L) {
            return current
        }

        val payload = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "VISIONOS")
                    put("clientVersion", "0.1")
                    put("deviceMake", "Apple")
                    put("deviceModel", "RealityDevice14,1")
                    put("osName", "visionOS")
                    put("osVersion", "1.3.21O771")
                })
            })
        }

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", VISIONOS_UA)
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful || resp.body == null) return null
                val json = JSONObject(resp.body!!.string())
                val vd = json.optJSONObject("responseContext")?.optString("visitorData", "")
                if (!vd.isNullOrBlank()) {
                    cachedVisitorData = vd
                    visitorDataFetchedAt = System.currentTimeMillis()
                    vd
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun searchVideoId(artist: String, title: String): String? {
        val cleanArtist = stripAccents(artist)
        val cleanTitle = stripAccents(title)
        val baseQuery = if (cleanArtist.isBlank() || cleanArtist.equals("Desconocido", ignoreCase = true) || cleanArtist.equals("Artista", ignoreCase = true)) {
            cleanTitle
        } else {
            "$cleanArtist - $cleanTitle"
        }.trim()
        if (baseQuery.isBlank()) return null

        // 1. YouTube Music InnerTube (WEB_REMIX) — prioriza canciones reales sobre vídeos aleatorios
        searchViaEndpoint(
            endpoint = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false",
            query = baseQuery,
            clientName = "WEB_REMIX",
            clientVersion = "1.20250312.01.00",
            origin = "https://music.youtube.com"
        )?.let { return it }

        // 2. Fallback: YouTube InnerTube (WEB)
        searchViaEndpoint(
            endpoint = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false",
            query = "$baseQuery audio",
            clientName = "WEB",
            clientVersion = "2.20250312.01.00",
            origin = "https://www.youtube.com"
        )?.let { return it }

        return null
    }

    private fun searchViaEndpoint(
        endpoint: String,
        query: String,
        clientName: String,
        clientVersion: String,
        origin: String
    ): String? {
        val payload = JSONObject().apply {
            put("query", query)
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", clientName)
                    put("clientVersion", clientVersion)
                    put("hl", "es")
                    put("gl", "ES")
                })
            })
        }

        val req = Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", VISIONOS_UA)
            .header("Origin", origin)
            .header("Referer", "$origin/")
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful || resp.body == null) return null
                val body = resp.body!!.string()
                val matcher = VIDEO_ID_REGEX.matcher(body)
                if (matcher.find()) matcher.group(1) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun resolveAudioStream(videoId: String): InnerTubeAudioStream? {
        for (attempt in 0..1) {
            val vd = getVisitorData(forceRefresh = attempt > 0) ?: continue
            val payload = JSONObject().apply {
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "VISIONOS")
                        put("clientVersion", "0.1")
                        put("deviceMake", "Apple")
                        put("deviceModel", "RealityDevice14,1")
                        put("osName", "visionOS")
                        put("osVersion", "1.3.21O771")
                        put("visitorData", vd)
                        put("hl", "es")
                        put("gl", "ES")
                    })
                })
            }

            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", VISIONOS_UA)
                .header("X-Goog-Visitor-Id", vd)
                .header("X-YouTube-Client-Name", "101")
                .header("X-YouTube-Client-Version", "0.1")
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful || resp.body == null) return@use
                    val json = JSONObject(resp.body!!.string())
                    val status = json.optJSONObject("playabilityStatus")?.optString("status", "")
                    if (!status.equals("OK", ignoreCase = true)) {
                        cachedVisitorData = null
                        return@use
                    }

                    val adaptive = json.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
                        ?: return@use

                    var bestMp4: InnerTubeAudioStream? = null
                    var bestMp4Bitrate = -1
                    var bestOther: InnerTubeAudioStream? = null
                    var bestOtherBitrate = -1

                    for (i in 0 until adaptive.length()) {
                        val fmt = adaptive.optJSONObject(i) ?: continue
                        val mime = fmt.optString("mimeType", "")
                        if (!mime.startsWith("audio/", ignoreCase = true)) continue
                        val url = fmt.optString("url", "")
                        if (url.isBlank()) continue
                        val bitrate = fmt.optInt("bitrate", 0)
                        val clen = fmt.optString("contentLength", "0").toLongOrNull() ?: 0L

                        if (mime.contains("audio/mp4", ignoreCase = true)) {
                            if (bitrate > bestMp4Bitrate) {
                                bestMp4Bitrate = bitrate
                                bestMp4 = InnerTubeAudioStream(url, VISIONOS_UA, clen, "m4a")
                            }
                        } else {
                            if (bitrate > bestOtherBitrate) {
                                bestOtherBitrate = bitrate
                                val ext = if (mime.contains("webm", ignoreCase = true)) "webm" else "m4a"
                                bestOther = InnerTubeAudioStream(url, VISIONOS_UA, clen, ext)
                            }
                        }
                    }

                    val chosen = bestMp4 ?: bestOther
                    if (chosen != null) return chosen
                }
            } catch (_: Exception) {}
        }
        return null
    }

    /**
     * Descarga el stream en bloques de 512 KB mediante el parámetro &range=start-end para evitar
     * el throttling de YouTube CDN y completar descargas en ~0.5-1.5 segundos.
     */
    suspend fun downloadStream(
        stream: InnerTubeAudioStream,
        destFile: File,
        onProgress: (Float) -> Unit
    ): Boolean {
        try {
            if (stream.contentLength <= 0L) {
                val req = Request.Builder()
                    .url(stream.url)
                    .header("User-Agent", stream.userAgent)
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful || resp.body == null) return false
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
                                if (total > 0) onProgress(written.toFloat() / total)
                            }
                        }
                    }
                }
                return destFile.exists() && destFile.length() > 1024
            }

            val totalBytes = stream.contentLength
            val chunkSize = 512L * 1024L
            var pos = 0L
            var totalWritten = 0L
            val buf = ByteArray(32 * 1024)
            val sep = if (stream.url.contains("?")) "&" else "?"

            FileOutputStream(destFile).use { outp ->
                while (pos < totalBytes) {
                    currentCoroutineContext().ensureActive()
                    val end = minOf(pos + chunkSize - 1, totalBytes - 1)
                    val chunkUrl = "${stream.url}${sep}range=$pos-$end"

                    var chunkOk = false
                    for (retry in 0..1) {
                        val req = Request.Builder()
                            .url(chunkUrl)
                            .header("User-Agent", stream.userAgent)
                            .build()
                        try {
                            client.newCall(req).execute().use { resp ->
                                if (resp.isSuccessful && resp.body != null) {
                                    resp.body!!.byteStream().use { inp ->
                                        var read: Int
                                        while (inp.read(buf).also { read = it } != -1) {
                                            currentCoroutineContext().ensureActive()
                                            outp.write(buf, 0, read)
                                            totalWritten += read
                                            onProgress((totalWritten.toFloat() / totalBytes).coerceIn(0f, 1f))
                                        }
                                    }
                                    chunkOk = true
                                }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {}
                        if (chunkOk) break
                    }

                    if (!chunkOk) {
                        try { destFile.delete() } catch (_: Exception) {}
                        return false
                    }
                    pos = end + 1
                }
                outp.flush()
            }

            return destFile.exists() && destFile.length() > 1024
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
