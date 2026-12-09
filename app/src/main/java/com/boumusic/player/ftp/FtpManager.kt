package com.boumusic.player.ftp

import android.content.Context
import android.os.Build
import com.boumusic.player.model.FtpConfig
import com.boumusic.player.model.FtpItem
import com.boumusic.player.smb.SmbManager
import com.boumusic.player.webdav.WebDavManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.coroutineContext

class FtpManager(private val context: Context? = null) {

    private var activeConfig: FtpConfig? = null
    val webDavManager = WebDavManager(context)
    val smbManager = SmbManager(context)

    val isConnected: Boolean
        get() = activeConfig != null

    val currentConfig: FtpConfig?
        get() = activeConfig

    fun disconnect() {
        activeConfig = null
    }

    private val profilesFile: File?
        get() = context?.let { File(it.filesDir, "ftp_profiles.json") }

    internal fun sanitizeHostAndPort(config: FtpConfig): Pair<String, Int> {
        var h = config.host.trim()
            .removePrefix("ftp://")
            .removePrefix("ftps://")
            .removePrefix("http://")
            .removePrefix("https://")
            .removePrefix("smb://")
            .removePrefix("\\\\")
            .trimEnd('/')
            .trim()

        var p = config.port
        if (h.contains(":")) {
            val idx = h.lastIndexOf(':')
            val pCandidate = h.substring(idx + 1).toIntOrNull()
            if (pCandidate != null && pCandidate in 1..65535) {
                p = pCandidate
                h = h.substring(0, idx).trim()
            }
        }
        val effectivePort = if (p in 1..65535) p else if (config.isSmb) 445 else if (config.isWebDav) 443 else 21
        return h to effectivePort
    }

    suspend fun getSavedConfigs(): List<FtpConfig> = withContext(Dispatchers.IO) {
        val list = mutableListOf<FtpConfig>()
        val file = profilesFile ?: return@withContext list
        if (!file.exists()) return@withContext list

        try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    FtpConfig(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        name = o.optString("name", "Servidor"),
                        host = o.optString("host", ""),
                        port = o.optInt("port", 21),
                        username = o.optString("username", "anonymous"),
                        password = o.optString("password", ""),
                        isFtps = o.optBoolean("isFtps", false),
                        isWebDav = o.optBoolean("isWebDav", false),
                        webDavPath = o.optString("webDavPath", "/"),
                        isSmb = o.optBoolean("isSmb", false),
                        smbShare = o.optString("smbShare", ""),
                        isSubsonic = o.optBoolean("isSubsonic", false)
                    )
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        list
    }

    private fun writeConfigs(file: File, list: List<FtpConfig>) {
        val arr = JSONArray()
        for (c in list) {
            val o = JSONObject()
            o.put("id", c.id)
            o.put("name", c.name)
            o.put("host", c.host)
            o.put("port", c.port)
            o.put("username", c.username)
            o.put("password", c.password)
            o.put("isFtps", c.isFtps)
            o.put("isWebDav", c.isWebDav)
            o.put("webDavPath", c.webDavPath)
            o.put("isSmb", c.isSmb)
            o.put("smbShare", c.smbShare)
            o.put("isSubsonic", c.isSubsonic)
            arr.put(o)
        }
        file.writeText(arr.toString(2), Charsets.UTF_8)
    }

    suspend fun saveConfig(config: FtpConfig) = withContext(Dispatchers.IO) {
        val file = profilesFile ?: return@withContext
        val list = getSavedConfigs().filter { it.id != config.id }.toMutableList()
        list.add(0, config)
        try {
            writeConfigs(file, list)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    suspend fun deleteConfig(id: String) = withContext(Dispatchers.IO) {
        val file = profilesFile ?: return@withContext
        val list = getSavedConfigs().filter { it.id != id }
        try {
            writeConfigs(file, list)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun createFtpClient(config: FtpConfig): FTPClient {
        val client = if (config.isFtps) {
            val trustAllManager = arrayOf<TrustManager>(
                object : X509TrustManager {
                    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                    override fun checkClientTrusted(certs: Array<X509Certificate>, authType: String) {}
                    override fun checkServerTrusted(certs: Array<X509Certificate>, authType: String) {}
                }
            )
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, trustAllManager, SecureRandom())
            FTPSClient(sslContext).apply {
                needClientAuth = false
                wantClientAuth = false
            }
        } else {
            FTPClient()
        }

        client.connectTimeout = 10000
        client.defaultTimeout = 15000
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                client.setDataTimeout(java.time.Duration.ofMillis(12000))
            } catch (_: Throwable) {}
        }
        client.controlEncoding = "UTF-8"
        client.autodetectUTF8 = true
        try {
            client.setPassiveNatWorkaroundStrategy { client.remoteAddress?.hostAddress ?: it }
        } catch (_: Throwable) {}
        return client
    }

    private fun configurePostLogin(client: FTPClient) {
        if (client is FTPSClient) {
            try {
                client.execPBSZ(0)
                client.execPROT("P")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun friendlyFtpException(e: Throwable, host: String, port: Int): Exception {
        val msg = e.message ?: ""
        return when {
            msg.contains("EPERM", ignoreCase = true) || msg.contains("Permission denied", ignoreCase = true) ->
                Exception("Acceso bloqueado a la red local ($host:$port). Concede el permiso 'Red local' en Ajustes > Aplicaciones > Boumusic > Permisos.")
            msg.contains("ECONNREFUSED", ignoreCase = true) || msg.contains("Connection refused", ignoreCase = true) ->
                Exception("Conexión rechazada en $host:$port. Comprueba que la IP, el puerto y el servidor FTP estén activos.")
            e is java.net.SocketTimeoutException || msg.contains("timed out", ignoreCase = true) ->
                Exception("Tiempo de espera agotado conectando a $host:$port. Comprueba que estás en el mismo Wi-Fi y que el firewall/permiso de red local lo permite.")
            e is java.net.UnknownHostException ->
                Exception("No se encuentra el host '$host'. Comprueba la dirección IP o nombre del servidor.")
            else ->
                Exception(msg.ifBlank { "Error al conectar con $host:$port (${e.javaClass.simpleName})" })
        }
    }

    private fun fetchFiles(client: FTPClient, targetPath: String): Array<FTPFile>? {
        if (targetPath == "/" || targetPath.isEmpty()) {
            val current = client.listFiles()
            if (current != null && current.isNotEmpty()) return current
            val empty = client.listFiles("")
            if (empty != null && empty.isNotEmpty()) return empty
            val slash = client.listFiles("/")
            if (slash != null && slash.isNotEmpty()) return slash
            return current ?: empty ?: slash
        }

        val direct = client.listFiles(targetPath)
        if (direct != null && direct.isNotEmpty()) return direct

        if (client.changeWorkingDirectory(targetPath)) {
            val res = client.listFiles()
            try { client.changeToParentDirectory() } catch (_: Exception) {}
            if (res != null && res.isNotEmpty()) return res
        }

        val alt = if (targetPath.startsWith("/")) targetPath.removePrefix("/") else "/$targetPath"
        return client.listFiles(alt) ?: direct
    }

    private fun isAudioExtension(name: String): Boolean {
        val ext = name.substringAfterLast(".", "").lowercase()
        return ext in setOf("mp3", "flac", "wav", "ogg", "m4a", "aac", "opus", "wma")
    }

    suspend fun connect(config: FtpConfig): Result<Boolean> = withContext(Dispatchers.IO) {
        if (config.isSmb) {
            val res = smbManager.testConnection(config)
            return@withContext if (res.isSuccess) {
                activeConfig = config
                saveConfig(config)
                Result.success(true)
            } else {
                Result.failure(res.exceptionOrNull() ?: Exception("No se pudo conectar a la carpeta compartida SMB"))
            }
        }

        if (config.isWebDav) {
            val res = webDavManager.testConnection(config)
            return@withContext if (res.isSuccess) {
                activeConfig = config
                saveConfig(config)
                Result.success(true)
            } else {
                Result.failure(res.exceptionOrNull() ?: Exception("No se pudo conectar a WebDAV"))
            }
        }

        val (host, port) = sanitizeHostAndPort(config)
        if (host.isBlank()) {
            return@withContext Result.failure(Exception("La dirección IP o host no puede estar vacía"))
        }

        val sanitizedConfig = config.copy(
            host = host,
            port = port,
            username = config.username.trim().ifBlank { "anonymous" }
        )

        var client: FTPClient? = null
        try {
            client = createFtpClient(sanitizedConfig)
            client.connect(host, port)

            val reply = client.replyCode
            if (!FTPReply.isPositiveCompletion(reply)) {
                client.disconnect()
                return@withContext Result.failure(Exception("El servidor FTP rechazó la conexión (Código: $reply)"))
            }

            val loggedIn = client.login(sanitizedConfig.username, sanitizedConfig.password)
            if (!loggedIn) {
                client.disconnect()
                return@withContext Result.failure(Exception("Autenticación fallida: usuario o contraseña incorrectos"))
            }

            configurePostLogin(client)
            client.enterLocalPassiveMode()
            client.setFileType(FTP.BINARY_FILE_TYPE)
            activeConfig = sanitizedConfig
            saveConfig(sanitizedConfig)
            try { client.disconnect() } catch (_: Exception) {}
            Result.success(true)
        } catch (e: Throwable) {
            Result.failure(friendlyFtpException(e, host, port))
        } finally {
            try { if (client?.isConnected == true) client.disconnect() } catch (_: Exception) {}
        }
    }

    suspend fun listFiles(path: String): Result<List<FtpItem>> = withContext(Dispatchers.IO) {
        val config = activeConfig ?: return@withContext Result.failure(Exception("No hay servidor configurado"))
        if (config.isSmb) {
            return@withContext try {
                val list = smbManager.listFiles(config, path)
                Result.success(list)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        if (config.isWebDav) {
            return@withContext try {
                val list = webDavManager.listFiles(config, path)
                Result.success(list)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        val (host, port) = sanitizeHostAndPort(config)
        var client: FTPClient? = null
        try {
            client = createFtpClient(config)
            client.connect(host, port)
            val loggedIn = client.login(config.username.trim().ifBlank { "anonymous" }, config.password)
            if (!loggedIn) {
                return@withContext Result.failure(Exception("Autenticación fallida en $host:$port"))
            }
            configurePostLogin(client)
            client.setFileType(FTP.BINARY_FILE_TYPE)
            client.enterLocalPassiveMode()

            val targetPath = if (path.isBlank()) "/" else path
            var files: Array<FTPFile>? = null
            try {
                files = fetchFiles(client, targetPath)
            } catch (ePasv: Exception) {
                // Reintentar en modo activo si el firewall bloquea puertos pasivos
                try {
                    client.enterLocalActiveMode()
                    files = fetchFiles(client, targetPath)
                } catch (_: Exception) {
                    throw ePasv
                }
            }

            val items = mutableListOf<FtpItem>()
            if (files != null && files.isNotEmpty()) {
                for (f in files) {
                    val name = f.name ?: continue
                    if (name == "." || name == "..") continue
                    val fullPath = if (targetPath.endsWith("/")) "$targetPath$name" else "$targetPath/$name"
                    items.add(FtpItem(name = name, path = fullPath, isDirectory = f.isDirectory, size = f.size))
                }
            } else {
                val names = try {
                    if (targetPath == "/") client.listNames() ?: client.listNames("") ?: client.listNames("/")
                    else client.listNames(targetPath) ?: client.listNames(targetPath.removePrefix("/"))
                } catch (_: Exception) {
                    null
                }
                if (names != null && names.isNotEmpty()) {
                    for (rawName in names) {
                        val name = rawName.substringAfterLast("/").substringAfterLast("\\").trim()
                        if (name.isEmpty() || name == "." || name == "..") continue
                        val fullPath = if (targetPath.endsWith("/")) "$targetPath$name" else "$targetPath/$name"
                        val isAudio = isAudioExtension(name)
                        val isDir = !isAudio && !name.contains(".")
                        items.add(FtpItem(name = name, path = fullPath, isDirectory = isDir, size = 0L))
                    }
                }
            }

            try { client.disconnect() } catch (_: Exception) {}
            val sorted = items.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            Result.success(sorted)
        } catch (e: Throwable) {
            Result.failure(friendlyFtpException(e, host, port))
        } finally {
            try { if (client?.isConnected == true) client.disconnect() } catch (_: Exception) {}
        }
    }

    suspend fun searchSongs(
        query: String,
        startPath: String = "/",
        maxResults: Int = 250,
        maxDepth: Int = 10,
        onFoundBatch: ((List<FtpItem>) -> Unit)? = null
    ): Result<List<FtpItem>> = withContext(Dispatchers.IO) {
        val config = activeConfig ?: return@withContext Result.failure(Exception("No hay servidor configurado"))
        val results = mutableListOf<FtpItem>()
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.add(Pair(if (startPath.isBlank()) "/" else startPath, 0))
        val lowerQuery = query.lowercase().trim()

        if (config.isSmb || config.isWebDav) {
            while (queue.isNotEmpty() && results.size < maxResults && coroutineContext.isActive) {
                val (currentDir, depth) = queue.removeFirst()
                if (depth > maxDepth) continue
                val items = try {
                    if (config.isSmb) smbManager.listFiles(config, currentDir) else webDavManager.listFiles(config, currentDir)
                } catch (e: Exception) {
                    emptyList()
                }

                var hasNewMatch = false
                for (item in items) {
                    if (!coroutineContext.isActive || results.size >= maxResults) break
                    if (item.isDirectory) {
                        if (depth < maxDepth) queue.add(Pair(item.path, depth + 1))
                    } else if (item.isAudio && item.name.lowercase().contains(lowerQuery)) {
                        results.add(item)
                        hasNewMatch = true
                    }
                }
                if (hasNewMatch) onFoundBatch?.invoke(results.toList())
            }
            return@withContext Result.success(results)
        }

        val (host, port) = sanitizeHostAndPort(config)
        val client = createFtpClient(config)
        try {
            client.connect(host, port)
            client.login(config.username.trim().ifBlank { "anonymous" }, config.password)
            configurePostLogin(client)
            client.enterLocalPassiveMode()
            client.setFileType(FTP.BINARY_FILE_TYPE)

            while (queue.isNotEmpty() && results.size < maxResults && coroutineContext.isActive) {
                val (currentDir, depth) = queue.removeFirst()
                if (depth > maxDepth) continue

                val files = try {
                    fetchFiles(client, currentDir)
                } catch (e: Exception) {
                    null
                } ?: continue

                var hasNewMatch = false

                for (f in files) {
                    if (!coroutineContext.isActive || results.size >= maxResults) break
                    val name = f.name ?: continue
                    if (name == "." || name == ".." || name.startsWith(".")) continue

                    val fullPath = if (currentDir.endsWith("/")) "$currentDir$name" else "$currentDir/$name"

                    if (f.isDirectory) {
                        if (depth < maxDepth) {
                            queue.add(Pair(fullPath, depth + 1))
                        }
                    } else {
                        val item = FtpItem(name = name, path = fullPath, isDirectory = false, size = f.size)
                        if (item.isAudio && name.lowercase().contains(lowerQuery)) {
                            results.add(item)
                            hasNewMatch = true
                        }
                    }
                }

                if (hasNewMatch) {
                    onFoundBatch?.invoke(results.toList())
                }
            }

            try { client.disconnect() } catch (_: Exception) {}
            Result.success(results)
        } catch (e: Throwable) {
            try { client.disconnect() } catch (_: Exception) {}
            Result.failure(friendlyFtpException(e, host, port))
        }
    }

    suspend fun listAllAudioFilesRecursively(
        startPath: String = "/",
        maxResults: Int = 3000,
        maxDepth: Int = 10,
        onProgress: ((Int) -> Unit)? = null
    ): Result<List<FtpItem>> = withContext(Dispatchers.IO) {
        val config = activeConfig ?: return@withContext Result.failure(Exception("No hay servidor configurado"))
        val results = mutableListOf<FtpItem>()
        val queue = ArrayDeque<Pair<String, Int>>()
        val rootPath = if (startPath.isBlank()) "/" else startPath
        queue.add(Pair(rootPath, 0))

        if (config.isSmb || config.isWebDav) {
            while (queue.isNotEmpty() && results.size < maxResults && coroutineContext.isActive) {
                val (currentDir, depth) = queue.removeFirst()
                if (depth > maxDepth) continue
                val items = try {
                    if (config.isSmb) smbManager.listFiles(config, currentDir) else webDavManager.listFiles(config, currentDir)
                } catch (e: Exception) {
                    emptyList()
                }

                val countBefore = results.size
                for (item in items) {
                    if (!coroutineContext.isActive || results.size >= maxResults) break
                    if (item.isDirectory) {
                        if (depth < maxDepth) queue.add(Pair(item.path, depth + 1))
                    } else if (item.isAudio) {
                        results.add(item)
                    }
                }
                if (results.size > countBefore) {
                    onProgress?.invoke(results.size)
                }
            }
            val sorted = results.sortedWith(
                compareBy({ it.path.substringBeforeLast("/") }, { it.name.lowercase() })
            )
            return@withContext Result.success(sorted)
        }

        val (host, port) = sanitizeHostAndPort(config)
        val client = createFtpClient(config)
        try {
            client.connect(host, port)
            client.login(config.username.trim().ifBlank { "anonymous" }, config.password)
            configurePostLogin(client)
            client.enterLocalPassiveMode()
            client.setFileType(FTP.BINARY_FILE_TYPE)

            while (queue.isNotEmpty() && results.size < maxResults && coroutineContext.isActive) {
                val (currentDir, depth) = queue.removeFirst()
                if (depth > maxDepth) continue

                val files = try {
                    fetchFiles(client, currentDir)
                } catch (e: Exception) {
                    null
                } ?: continue

                val countBefore = results.size
                for (f in files) {
                    if (!coroutineContext.isActive || results.size >= maxResults) break
                    val name = f.name ?: continue
                    if (name == "." || name == ".." || name.startsWith(".")) continue

                    val fullPath = if (currentDir.endsWith("/")) "$currentDir$name" else "$currentDir/$name"

                    if (f.isDirectory) {
                        if (depth < maxDepth) {
                            queue.add(Pair(fullPath, depth + 1))
                        }
                    } else {
                        val item = FtpItem(name = name, path = fullPath, isDirectory = false, size = f.size)
                        if (item.isAudio) {
                            results.add(item)
                        }
                    }
                }

                if (results.size > countBefore) {
                    onProgress?.invoke(results.size)
                }
            }

            try { client.disconnect() } catch (_: Exception) {}
            val sorted = results.sortedWith(
                compareBy({ it.path.substringBeforeLast("/") }, { it.name.lowercase() })
            )
            Result.success(sorted)
        } catch (e: Throwable) {
            try { client.disconnect() } catch (_: Exception) {}
            Result.failure(friendlyFtpException(e, host, port))
        }
    }

    fun openNewClient(): FTPClient? {
        val config = activeConfig ?: return null
        if (config.isWebDav || config.isSmb) return null
        return try {
            val (host, port) = sanitizeHostAndPort(config)
            val client = createFtpClient(config)
            client.defaultTimeout = 30000
            client.connect(host, port)
            client.login(config.username.trim().ifBlank { "anonymous" }, config.password)
            configurePostLogin(client)
            client.enterLocalPassiveMode()
            client.setFileType(FTP.BINARY_FILE_TYPE)
            client
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun openWebDavStream(remotePath: String, offset: Long = 0L): InputStream? {
        val config = activeConfig ?: return null
        return webDavManager.openAudioStream(config, remotePath, offset)
    }

    fun openSmbStream(remotePath: String, offset: Long = 0L): InputStream? {
        val config = activeConfig ?: return null
        return smbManager.openAudioStream(config, remotePath, offset)
    }

    suspend fun downloadSong(remotePath: String, destFile: File, onProgress: (Int) -> Unit): Result<Boolean> = withContext(Dispatchers.IO) {
        val config = activeConfig ?: return@withContext Result.failure(Exception("No conectado a servidor"))
        if (config.isSmb) {
            val success = smbManager.downloadFile(config, remotePath, destFile) { progress ->
                onProgress((progress * 100).toInt())
            }
            return@withContext if (success) Result.success(true) else Result.failure(Exception("Error al descargar archivo de SMB"))
        }

        if (config.isWebDav) {
            val success = webDavManager.downloadFile(config, remotePath, destFile) { progress ->
                onProgress((progress * 100).toInt())
            }
            return@withContext if (success) Result.success(true) else Result.failure(Exception("Error al descargar archivo de WebDAV"))
        }

        val (host, port) = sanitizeHostAndPort(config)
        var client: FTPClient? = null
        try {
            client = createFtpClient(config)
            client.connect(host, port)
            client.login(config.username.trim().ifBlank { "anonymous" }, config.password)
            configurePostLogin(client)
            client.enterLocalPassiveMode()
            client.setFileType(FTP.BINARY_FILE_TYPE)

            val alt = if (remotePath.startsWith("/")) remotePath.removePrefix("/") else "/$remotePath"
            val inputStream: InputStream = client.retrieveFileStream(remotePath)
                ?: client.retrieveFileStream(alt)
                ?: return@withContext Result.failure(Exception("No se pudo abrir el archivo remoto"))

            inputStream.use { inp ->
                FileOutputStream(destFile).use { out ->
                    val buffer = ByteArray(32768)
                    var bytesRead: Int
                    while (inp.read(buffer).also { bytesRead = it } != -1) {
                        out.write(buffer, 0, bytesRead)
                    }
                    out.flush()
                }
            }
            client.completePendingCommand()
            Result.success(true)
        } catch (e: Throwable) {
            Result.failure(friendlyFtpException(e, host, port))
        } finally {
            try { if (client?.isConnected == true) client.disconnect() } catch (_: Exception) {}
        }
    }

    fun getActiveConfig(): FtpConfig? = activeConfig

    suspend fun uploadSong(
        config: FtpConfig,
        remoteDir: String,
        localFile: File,
        onProgress: (Float) -> Unit = {}
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (config.isSmb) {
            return@withContext smbManager.uploadFile(config, remoteDir, localFile, onProgress)
        }
        if (config.isWebDav) {
            return@withContext webDavManager.uploadFile(config, remoteDir, localFile, onProgress)
        }

        val (host, port) = sanitizeHostAndPort(config)
        var client: FTPClient? = null
        try {
            client = createFtpClient(config)
            client.connectTimeout = 15000
            client.defaultTimeout = 20000
            client.connect(host, port)

            val user = config.username.trim().ifBlank { "anonymous" }
            val loginOk = client.login(user, config.password)
            if (!loginOk) {
                return@withContext Result.failure(Exception("Fallo de autenticación FTP: ${client.replyString}"))
            }

            configurePostLogin(client)
            client.enterLocalPassiveMode()
            client.setFileType(FTP.BINARY_FILE_TYPE)

            val dir = remoteDir.trim().ifBlank { "/" }
            if (dir != "/" && dir.isNotBlank()) {
                val parts = dir.split('/').filter { it.isNotBlank() }
                var curr = ""
                for (p in parts) {
                    curr = "$curr/$p"
                    client.makeDirectory(curr)
                }
                client.changeWorkingDirectory(dir)
            }

            val targetName = localFile.name
            val totalBytes = localFile.length()
            val input = localFile.inputStream()
            val output = client.storeFileStream(targetName)
                ?: return@withContext Result.failure(Exception("No se pudo iniciar la subida a FTP (${client.replyString})"))

            input.use { inStream ->
                output.use { outStream ->
                    val buffer = ByteArray(32 * 1024)
                    var bytesRead: Int
                    var totalWritten = 0L
                    while (inStream.read(buffer).also { bytesRead = it } != -1) {
                        outStream.write(buffer, 0, bytesRead)
                        totalWritten += bytesRead
                        if (totalBytes > 0) {
                            onProgress(totalWritten.toFloat() / totalBytes)
                        }
                    }
                }
            }
            val completed = client.completePendingCommand()
            if (completed) Result.success(Unit) else Result.failure(Exception("Subida incompleta: ${client.replyString}"))
        } catch (e: Throwable) {
            e.printStackTrace()
            Result.failure(friendlyFtpException(e, host, port))
        } finally {
            try {
                if (client != null && client.isConnected) {
                    client.logout()
                    client.disconnect()
                }
            } catch (_: Exception) {}
        }
    }

    suspend fun deleteSong(
        remotePath: String,
        configOverride: FtpConfig? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val config = configOverride ?: activeConfig
            ?: return@withContext Result.failure(Exception("No hay servidor conectado"))

        if (config.isSmb) {
            return@withContext smbManager.deleteFile(config, remotePath)
        }
        if (config.isWebDav) {
            return@withContext webDavManager.deleteFile(config, remotePath)
        }
        if (config.isSubsonic) {
            return@withContext Result.failure(Exception("Los servidores Subsonic/Navidrome no permiten borrar archivos"))
        }

        val (host, port) = sanitizeHostAndPort(config)
        var client: FTPClient? = null
        try {
            client = createFtpClient(config)
            client.connect(host, port)

            val loginOk = client.login(config.username.trim().ifBlank { "anonymous" }, config.password)
            if (!loginOk) {
                return@withContext Result.failure(Exception("Fallo de autenticación FTP: ${client.replyString?.trim()}"))
            }

            configurePostLogin(client)
            client.enterLocalPassiveMode()

            val alt = if (remotePath.startsWith("/")) remotePath.removePrefix("/") else "/$remotePath"
            val deleted = client.deleteFile(remotePath) || client.deleteFile(alt)
            if (deleted) {
                Result.success(Unit)
            } else {
                Result.failure(Exception("El servidor FTP no permitió borrar el archivo (${client.replyString?.trim() ?: "sin permiso"})"))
            }
        } catch (e: Throwable) {
            e.printStackTrace()
            Result.failure(friendlyFtpException(e, host, port))
        } finally {
            try {
                if (client != null && client.isConnected) {
                    client.logout()
                    client.disconnect()
                }
            } catch (_: Exception) {}
        }
    }
}
