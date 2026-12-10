# 🎵 Boumusic — Reproductor de Música Nativo para Android

[![Release](https://img.shields.io/github/v/release/bouet21/Boumusic-mobile?color=00F5D4&label=Versi%C3%B3n%20v2.4.1)](https://github.com/bouet21/Boumusic-mobile/releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%20%E2%80%93%2017%20(API%2024%E2%80%9337)-7B2CBF)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-blue)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-brightgreen)](https://developer.android.com/jetpack/compose)
[![CI/CD](https://img.shields.io/badge/CI%2FCD-GitHub%20Actions-blueviolet)](https://github.com/bouet21/Boumusic-mobile/actions)
[![No Ads](https://img.shields.io/badge/Publicidad-0%25%20(Sin%20Anuncios)-success)](#)

**Boumusic** es un reproductor de música nativo para Android (**compatible desde Android 7.0 hasta Android 17 / API 24–37**) diseñado desde cero para disfrutar de tu música local y remota con la máxima fidelidad, interfaz futurista personalizable con temas oscuros neón, cero anuncios y herramientas de nivel profesional: **soporte para servidores Subsonic / Navidrome / Jellyfin**, **personalización completa de interfaz**, **descargador integrado con guardado nativo MediaStore (Scoped Storage) y subida directa a SMB, FTP y WebDAV**, **borrado de canciones locales y remotas**, **crossfade configurable y normalización de volumen**, **filtros de biblioteca con lista negra de carpetas**, **historial y estadísticas tipo Wrapped**, y **sincronización automática en red local con Boumusic Desktop**.

> 🖥️ **¿Buscas la versión de PC (Windows y Linux)?** Visita el repositorio oficial de **[Boumusic Desktop (`bouet21/Boumusic`)](https://github.com/bouet21/Boumusic)**.

---

## 📲 Descarga Directa (v2.4.1)

Descarga la versión más reciente en formato APK firmada y verificada, lista para instalar en móviles con **Android 7 a 17** (incluyendo Samsung Galaxy Note 10+, Android 10–16 y Android 17):

👉 **[Descargar Boumusic v2.4.1 (APK)](https://github.com/bouet21/Boumusic-mobile/releases/download/v2.4.1/Boumusic.apk)**  
*(o consulta todas las versiones en la sección de [Releases de GitHub](https://github.com/bouet21/Boumusic-mobile/releases))*

### 🔒 Verificación de Integridad (SHA-256)

```text
6459c192b527ee6cfa0378ec7f52efc03ae6127a7e5c547e7a9131d995e51564  Boumusic.apk
```

---

## 🛠️ Novedades de la v2.4.1

* ✈️ **Modo Offline multi-pista y en Playlists**: corregido el paso a la segunda pista offline y evitado el salto automático al reproducir temas remotos ya guardados offline dentro de playlists sin conexión.
* 🖼️ **Carátula HD en descargas `.m4a`**: las canciones descargadas por YouTube InnerTube guardan y muestran automáticamente su carátula HD.
* 🔀 **Auto-play al pulsar *Siguiente*** + refresco en vivo de Listas Inteligentes y visualizador a 30 FPS.

---

## 🆕 Novedades de la v2.4.0: Favoritas, Modo Offline, Editor de Tags, Visualizador y Descargador Pro

* ❤️ **Favoritas y Listas Inteligentes**: botón de *Me gusta (❤️)* en canciones y reproductor (sincronizado en backup JSON con PC Desktop) + 4 listas automáticas (*❤️ Favoritas*, *🆕 Recientes*, *🔥 Más escuchadas* y *✨ Sin escuchar*).
* ✈️ **Modo Offline para Servidores Remotos (SMB / FTP / FTPS / WebDAV / Subsonic)**: guarda pistas o carpetas enteras del servidor en el teléfono para reproducirlas sin conexión o en modo avión desde la tarjeta **Modo Offline**.
* 🏷️ **Editor de Metadatos y Carátulas HD**: nueva opción *"Editar metadatos y carátula"* con autocompletado online de metadatos y carátulas HD, selección desde galería, escritor nativo ID3v2.3+APIC para MP3 y persistencia compatible con Scoped Storage (Android 10–17).
* 📊 **Visualizador de Audio Neón**: espectro de barras reactivo en el reproductor a pantalla completa (sin pedir permiso de micrófono), activable desde *Ajustes*.
* 📥 **Descargador Pro**: nuevos toggles para **carátula HD incrustada**, **organización en subcarpetas** (`Music/Boumusic/<Álbum o Artista>` y remoto) y **auto-crear playlist** al descargar todas.
* 🔀 **Radio Infinita / Auto-play Inteligente**: continúa automáticamente con canciones similares de tu biblioteca al acabar la cola (`∞` en el reproductor o en *Ajustes*).
* 🔄 **Buscador de Actualizaciones Integrado**: comprobación silenciosa al arrancar y botón manual en *Ajustes* conectado a GitHub Releases.

---

## 🆕 Novedades de la v2.3.3: Nuevo Motor de Descarga Directo (YouTube InnerTube)

* ⚡ **Descarga directa sin webs externas**: sustituidos `loader.to`, `Piped` e `Invidious` (bloqueados con 403/SSL) por `YouTubeInnerTubeExtractor` (búsqueda en YouTube Music `WEB_REMIX` + cliente `VISIONOS` con `visitorData` + descarga en bloques de 512 KB `&range=`).
* 🚀 **Alta velocidad y fiabilidad**: descarga pistas completas (`.m4a` AAC) en ~0,5–1,5 segundos sin throttling, manteniendo PC Companion (Wi-Fi local) y JioSaavn verificado como respaldo.

---

## 🆕 Novedades de la v2.3.2: Conexión FTP/FTPS y Permiso de Red Local (Android 17)

* 🔐 **Permiso `ACCESS_LOCAL_NETWORK` (Android 17 / API 37+)**: declarado en el manifest y solicitado automáticamente en tiempo de ejecución al iniciar o al conectar a servidores en red local (FTP, SMB, WebDAV).
* 📡 **Motor FTP/FTPS reforzado**: saneamiento de host/puerto y espacios (`ftp://ip:puerto`), soporte para certificados FTPS autofirmados en red local, codificación UTF-8, `setPassiveNatWorkaroundStrategy` y fallback automático de modo pasivo a activo y `listNames()`.
* 💬 **Diagnóstico claro en Servidores**: banner de error visible en la lista de servidores guardados y cierre automático del diálogo de añadir servidor al conectar.

---

## 🆕 Novedades de la v2.3.1: Descargador Renovado & Scoped Storage

* 🎯 **Búsqueda precisa y sin canciones equivocadas**:
  * Normalización correcta de tildes (Unicode NFD) y validación estricta de coincidencia de título + artista en `HighFidelityAudioResolver`.
  * Decodificación Base64 compatible con todas las versiones de Android (API 24–37).
* 💾 **Guardado nativo en Android 10–17 (Scoped Storage)**:
  * Las descargas locales se guardan directamente en la carpeta pública `Music/Boumusic` mediante **`MediaStore.Audio.Media`** con `IS_PENDING`, apareciendo al instante en la biblioteca sin permisos extra y sin perderse al desinstalar la app.
* 🔗 **Spotify sueltos y YouTube directo**:
  * Extracción real de artista, duración y carátula en enlaces de pista individual de Spotify y soporte directo para pegar enlaces de **YouTube / YouTube Music**.
* ⚡ **Cola robusta y servidores remotos corregidos**:
  * Semáforo de concurrencia (máx. 3 descargas simultáneas), carpetas temporales aisladas por tarea, cancelación real al pulsar `X`, botón de **Reintentar** en tareas fallidas y timeout de 60 s para el modo PC Companion.
  * Subidas SMB y WebDAV sin carpetas duplicadas, URLs codificadas con espacios/acentos y exclusión automática de servidores Subsonic/Navidrome (solo lectura) en los destinos de subida.

---

## 📱 Novedades de la v2.3.0: Soporte Completo Android 10–17 (API 29–37)

* **Compatibilidad ampliada (`minSdk = 24`, `compileSdk = 37`, `targetSdk = 37`)**:
  * Permisos adaptados a cada generación de Android (`READ_EXTERNAL_STORAGE` en Android 7–12, `READ_MEDIA_AUDIO` en Android 13–17, `POST_NOTIFICATIONS` en Android 13+ y `foregroundServiceType="mediaPlayback"` en Android 14+).
  * Firma de release persistente **RSA-2048 (`SHA256withRSA`) con esquemas v1 + v2 + v3** verificada automáticamente con `apksigner` en CI para garantizar instalaciones limpias en dispositivos Samsung/One UI (como Galaxy Note 10+ con Android 10–12) y versiones modernas hasta Android 17.

---

## 🗑️ Novedades de la v2.2.0: Borrar Canciones y Mejoras de Interfaz Móvil

* **Botón "Borrar canción" en el menú de 3 puntitos (⋮)**:
  * Permite eliminar canciones físicas de tu almacenamiento local (con soporte nativo de consentimiento `MediaStore.createDeleteRequest` / `RecoverableSecurityException` en Android 10–17) y archivos en servidores remotos **SMB, FTP y WebDAV**.
  * Incluye diálogo de confirmación y limpia automáticamente reproducción activa, cola y listas.
* **Textos y botones adaptados a pantallas móviles**:
  * Corrección de textos largos, etiquetas truncadas y desbordamientos en las pantallas de biblioteca, listas, servidores, reproductor y ajustes.

---

## 📡 Novedades de la v2.1.0: Ecosistema Multiplataforma y Subsonic

* **Soporte Protocolo Subsonic / Navidrome**:
  * Integración en el modelo de servidores remotos compatible con Boumusic Desktop.
  * Interoperabilidad en backup JSON y sincronización LAN directa.
* **Capturas y Documentación Visual Sincronizada**:
  * Guías visuales y capturas compartidas en `docs/screenshots/`.

---

## 🎨 Novedades de la v2.0.1: Personalización Completa de la Interfaz

* **Pestaña de Personalización en Ajustes**:
  * Pestañas fluidas en el diálogo de ajustes para separar la configuración general/audio del diseño visual.
* **Temas Predefinidos (Presets)**:
  * Selección con un toque entre estilos únicos: *Boumusic Cyberpunk*, *Midnight AMOLED* (negro absoluto para pantallas OLED), *Neon Sunset*, *Emerald Matrix*, *Synthwave 80s*, *Solar Amber* y *Rose Gold*.
* **Paleta de Colores a Medida**:
  * Elige tus propios tonos para el color primario, secundario y fondos base.
* **Fondo de Pantalla Personalizado**:
  * Carga cualquier imagen o wallpaper desde la galería de tu dispositivo con selector interactivo y control deslizante de atenuación (*dimming*) de 0% a 90%.
* **Control de Animaciones y Restauración**:
  * Interruptor para activar/desactivar animaciones y botón para restaurar valores por defecto en un toque.

---

## 🚀 Novedades de la v2.0.0: Módulo SpotDL & Guardado Directo a SMB / FTP

* **Búsqueda Universal de Música**:
  * Pega enlaces de Spotify (canción, álbum o playlist), enlaces de YouTube o escribe el nombre del artista/canción con paginación (+25 resultados).
* **Guardado Local o Remoto**:
  * Guarda en la carpeta pública `Music/Boumusic/` del teléfono o sube directamente a tus servidores **SMB, FTP o WebDAV**.
* **Sinergia con Boumusic Desktop en Red Local**:
  * Si tienes abierto `Boumusic Desktop` en tu PC en el mismo Wi-Fi, el móvil puede delegar la descarga al PC o resolverla directamente desde la nube.

---

## ✨ Características Consolidadas

### 🎚️ Audio Avanzado y Biblioteca Inteligente
* **Crossfade configurable (0–10 s)** y **normalización de volumen (Loudness Enhancer)** con ecualizador integrado.
* **Lista negra de carpetas y filtro inteligente**: oculta notas de voz de WhatsApp/Telegram y pistas cortas por duración mínima.
* **Ordenación flexible**: Por defecto, Título (A-Z), Artista (A-Z), Duración y Más recientes.

### 🌐 Servidores Remotos y Sincronización
* **SMB2/SMB3 (Windows y Linux Samba)**, **FTP / FTPS**, **WebDAV (Nextcloud/NAS)** y **Subsonic / Navidrome**.
* **Backup JSON y Listas M3U8** totalmente interoperables con Boumusic Desktop.
* **Transferencia Wi-Fi para PC** con servidor web integrado y **compartir por Bluetooth / Quick Share / QR**.
* **Historial y Estadísticas (Wrapped)** con conteo de reproducciones y tiempo total de escucha.
* **Internacionalización** automática en Español e Inglés.

---

## 🛠️ Tecnologías Utilizadas

* **Lenguaje:** Kotlin 2.0 (JVM 17)
* **SDK Android:** `minSdk = 24` (Android 7.0) • `compileSdk / targetSdk = 37` (Android 17)
* **UI:** Jetpack Compose + Material 3 (Tema Neón Oscuro)
* **Audio Engine:** AndroidX Media3 ExoPlayer 1.5.1 + MediaSessionService + LoudnessEnhancer + Equalizer
* **Red:** OkHttp 4.12.0 (WebDAV/HTTP) + SMBJ 0.13.0 (SMB2/SMB3) + Apache Commons Net 3.10.0 (FTP/FTPS)
* **Carga de Imágenes:** Coil Compose 2.7.0
* **Códigos QR:** Google ZXing 3.5.3
* **CI/CD:** GitHub Actions con tests unitarios, firma persistente v1/v2/v3 y verificación `apksigner`

---

## 📄 Licencia

Este proyecto es código abierto y está disponible bajo los términos de la licencia MIT.
