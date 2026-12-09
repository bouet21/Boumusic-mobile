package com.boumusic.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import com.boumusic.player.ui.screens.MainScreen
import com.boumusic.player.ui.theme.BoumusicTheme
import com.boumusic.player.ui.viewmodel.MusicViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: MusicViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        com.boumusic.player.ui.theme.ThemeManager.init(this)

        if (intent?.getBooleanExtra("open_stats", false) == true) {
            viewModel.setShowStatsDialog(true)
        }

        setContent {
            BoumusicTheme {
                // Determinar permisos según versión de Android (incluyendo ACCESS_LOCAL_NETWORK en Android 17 / API 37+)
                val requiredPermissions = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.READ_MEDIA_AUDIO)
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                        add(Manifest.permission.READ_EXTERNAL_STORAGE)
                        add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    } else {
                        add(Manifest.permission.READ_EXTERNAL_STORAGE)
                    }
                    if (Build.VERSION.SDK_INT >= 37) {
                        add("android.permission.ACCESS_LOCAL_NETWORK")
                    }
                }.toTypedArray()

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { permissions ->
                    val audioGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        permissions[Manifest.permission.READ_MEDIA_AUDIO] == true ||
                            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
                    } else {
                        permissions[Manifest.permission.READ_EXTERNAL_STORAGE] == true ||
                            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                    }
                    viewModel.setPermissionGranted(audioGranted)
                }

                // En Android 17 (API 37+), solicitar permiso de red local si aún no está concedido
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= 37) {
                        val hasLocalNet = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            "android.permission.ACCESS_LOCAL_NETWORK"
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!hasLocalNet) {
                            permissionLauncher.launch(arrayOf("android.permission.ACCESS_LOCAL_NETWORK"))
                        }
                    }
                }

                // Comprobar estado inicial de permisos
                val hasAudioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.READ_MEDIA_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    ) == PackageManager.PERMISSION_GRANTED
                }

                viewModel.setPermissionGranted(hasAudioPermission)

                MainScreen(
                    viewModel = viewModel,
                    onRequestPermission = {
                        permissionLauncher.launch(requiredPermissions)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("open_stats", false)) {
            viewModel.setShowStatsDialog(true)
        }
    }
}
