package com.boumusic.player

import com.boumusic.player.audio.EqualizerBand
import com.boumusic.player.model.FtpConfig
import com.boumusic.player.model.FtpItem
import com.boumusic.player.model.SongSortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoumusicLogicTest {

    @Test
    fun testFtpItemAudioDetection() {
        val mp3Item = FtpItem("song.mp3", "/music/song.mp3", false, 5000000L)
        assertTrue(mp3Item.isAudio)

        val flacItem = FtpItem("track.FLAC", "/music/track.FLAC", false, 25000000L)
        assertTrue(flacItem.isAudio)

        val opusItem = FtpItem("voice.opus", "/audio/voice.opus", false, 100000L)
        assertTrue(opusItem.isAudio)

        val folderItem = FtpItem("Rock", "/music/Rock", true, 0L)
        assertFalse(folderItem.isAudio)

        val textItem = FtpItem("lyrics.txt", "/music/lyrics.txt", false, 1200L)
        assertFalse(textItem.isAudio)
    }

    @Test
    fun testFtpConfigProtocolLabels() {
        val ftpConfig = FtpConfig(name = "Standard FTP", host = "192.168.1.10", port = 21, isFtps = false, isWebDav = false)
        assertEquals("FTP", ftpConfig.protocolLabel)

        val ftpsConfig = FtpConfig(name = "Secure FTPS", host = "192.168.1.10", port = 21, isFtps = true, isWebDav = false)
        assertEquals("FTPS", ftpsConfig.protocolLabel)

        val webDavConfig = FtpConfig(name = "Nextcloud", host = "cloud.example.com", port = 443, isFtps = false, isWebDav = true)
        assertEquals("WebDAV", webDavConfig.protocolLabel)

        val smbConfig = FtpConfig(name = "PC Windows", host = "192.168.1.100", port = 445, isSmb = true, smbShare = "Musica")
        assertEquals("SMB (Windows/Linux)", smbConfig.protocolLabel)
        assertEquals("Musica", smbConfig.cleanSmbShare)
    }

    @Test
    fun testEqualizerBandLevel() {
        val band = EqualizerBand(0, 60, -1500, 1500, 0)
        assertEquals(0.toShort(), band.currentLevel)
        val updated = band.copy(currentLevel = 500)
        assertEquals(500.toShort(), updated.currentLevel)
    }

    @Test
    fun testSongSortOrderValues() {
        assertEquals("Por defecto", SongSortOrder.DEFAULT.displayName)
        assertEquals("Título (A-Z)", SongSortOrder.TITLE_ASC.displayName)
        assertEquals("Artista (A-Z)", SongSortOrder.ARTIST_ASC.displayName)
        assertEquals("Duración", SongSortOrder.DURATION_DESC.displayName)
        assertEquals("Más recientes", SongSortOrder.RECENT.displayName)
    }

    @Test
    fun testAudioMetadataHelper() {
        val (artist, title) = com.boumusic.player.downloader.AudioMetadataHelper.parseFileNameMetadata("Queen - Bohemian Rhapsody.mp3")
        assertEquals("Queen", artist)
        assertEquals("Bohemian Rhapsody", title)

        val (a2, t2) = com.boumusic.player.downloader.AudioMetadataHelper.parseFileNameMetadata("Alone Track.wav")
        assertEquals("Desconocido", a2)
        assertEquals("Alone Track", t2)
    }

    @Test
    fun testDownloadModels() {
        val track = com.boumusic.player.downloader.DownloadTrackItem(
            id = "t1",
            title = "Bohemian Rhapsody",
            artist = "Queen",
            album = "A Night at the Opera",
            durationMs = 354000L
        )
        assertEquals("5:54", track.formattedDuration)
        assertEquals("Queen • A Night at the Opera", track.displaySubtitle)

        val destLocal = com.boumusic.player.downloader.DownloadDestination(
            type = com.boumusic.player.downloader.DestinationType.LOCAL,
            label = "Almacenamiento del Teléfono"
        )
        assertEquals(com.boumusic.player.downloader.DestinationType.LOCAL, destLocal.type)

        val destSmb = com.boumusic.player.downloader.DownloadDestination(
            type = com.boumusic.player.downloader.DestinationType.SMB,
            label = "Servidor SMB",
            remoteSubPath = "Musica"
        )
        assertEquals(com.boumusic.player.downloader.DestinationType.SMB, destSmb.type)
        assertEquals("Musica", destSmb.remoteSubPath)
    }

    @Test
    fun testHighFidelityResolverDiacriticsAndMatching() {
        val resolver = com.boumusic.player.downloader.HighFidelityAudioResolver
        assertEquals("depresion sonora", resolver.normalizeForMatch("Depresión Sonora"))
        assertEquals("como todo el mundo", resolver.normalizeForMatch("Como todo el Mundo (Official Audio)"))

        assertTrue(
            resolver.isTrackMatch(
                requestedArtist = "Depresión Sonora",
                requestedTitle = "Como todo el Mundo",
                candidateArtist = "Depresion Sonora",
                candidateTitle = "Como Todo El Mundo"
            )
        )
        assertFalse(
            resolver.isTrackMatch(
                requestedArtist = "Depresión Sonora",
                requestedTitle = "Como todo el Mundo",
                candidateArtist = "Arijit Singh",
                candidateTitle = "Tum Hi Ho"
            )
        )
    }

    @Test
    fun testFtpSanitizeHostAndPort() {
        val mgr = com.boumusic.player.ftp.FtpManager()
        val (h1, p1) = mgr.sanitizeHostAndPort(FtpConfig(host = "  ftp://192.168.1.50:2121/ ", port = 21))
        assertEquals("192.168.1.50", h1)
        assertEquals(2121, p1)

        val (h2, p2) = mgr.sanitizeHostAndPort(FtpConfig(host = "192.168.1.20 ", port = 21))
        assertEquals("192.168.1.20", h2)
        assertEquals(21, p2)
    }

    @Test
    fun testYouTubeInnerTubeUrlParsing() {
        val ext = com.boumusic.player.downloader.YouTubeInnerTubeExtractor
        assertEquals("pHD8ec0rsH0", ext.extractVideoIdFromUrl("https://www.youtube.com/watch?v=pHD8ec0rsH0"))
        assertEquals("Cr8K88UcO0s", ext.extractVideoIdFromUrl("https://youtu.be/Cr8K88UcO0s?si=abc"))
        assertEquals("fJ9rUzIMcZQ", ext.extractVideoIdFromUrl("https://music.youtube.com/watch?v=fJ9rUzIMcZQ&feature=share"))
        assertEquals("5g2hT4GmAGU", ext.extractVideoIdFromUrl("https://www.youtube.com/shorts/5g2hT4GmAGU"))
    }

    @Test
    fun testUpdateCheckerVersionComparison() {
        val u = com.boumusic.player.util.UpdateChecker
        assertTrue(u.isNewerVersion("v2.5.0", "2.4.0"))
        assertTrue(u.isNewerVersion("2.4.1", "2.4.0"))
        assertFalse(u.isNewerVersion("v2.4.0", "2.4.0"))
        assertFalse(u.isNewerVersion("v2.3.3", "2.4.0"))
    }

    @Test
    fun testId3v23TagHeaderAndRoundTrip() {
        val editor = com.boumusic.player.audio.AndroidTagEditor
        val fakeAudio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        val fakeJpeg = ByteArray(300) { 0x55 }
        val tmp = java.io.File.createTempFile("boumusic_id3_test_", ".mp3")
        try {
            tmp.writeBytes(fakeAudio)
            val ok = editor.writeId3v23Tag(tmp, "Canción Prueba", "Bouet", "Álbum Test", "Pop", fakeJpeg)
            assertTrue("writeId3v23Tag debe escribir el encabezado ID3v2.3", ok)
            val written = tmp.readBytes()
            assertEquals('I'.code.toByte(), written[0])
            assertEquals('D'.code.toByte(), written[1])
            assertEquals('3'.code.toByte(), written[2])
            val audioStart = editor.findId3v2EndOffset(written)
            assertTrue("El fin del ID3v2 debe ser > 300 bytes", audioStart > 300)
            assertEquals(fakeAudio.size, written.size - audioStart)
            assertEquals(0xFF.toByte(), written[audioStart])
            assertEquals(0xFB.toByte(), written[audioStart + 1])

            // Sobrescribir de nuevo no debe duplicar etiquetas ni corromper frames de audio
            val ok2 = editor.writeId3v23Tag(tmp, "Nuevo Título", "Otro Artista", "Nuevo Álbum", "Rock", null)
            assertTrue(ok2)
            val written2 = tmp.readBytes()
            val audioStart2 = editor.findId3v2EndOffset(written2)
            assertEquals(fakeAudio.size, written2.size - audioStart2)
            assertEquals(0xFF.toByte(), written2[audioStart2])
        } finally {
            tmp.delete()
        }
    }
}
