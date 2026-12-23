package com.omniplay.player

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.omniplay.player.data.MediaScanner
import com.omniplay.player.data.PlaybackHistoryStore
import com.omniplay.player.model.HistoryEntry
import com.omniplay.player.model.MediaItem
import com.omniplay.player.ui.library.LibraryScreen
import com.omniplay.player.ui.player.PlayerScreen
import com.omniplay.player.ui.theme.OmniPlayTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var externalMediaState = mutableStateOf<MediaItem?>(null)
    private var isInPipModeState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleViewIntent(intent)

        val historyStore = PlaybackHistoryStore(applicationContext)

        setContent {
            OmniPlayTheme {
                val scope = rememberCoroutineScope()
                var videos by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
                var audioFiles by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
                var history by remember { mutableStateOf<List<HistoryEntry>>(historyStore.loadHistory()) }
                var isLoading by remember { mutableStateOf(false) }
                var activeMedia by remember { mutableStateOf<MediaItem?>(null) }
                var hasPermission by remember { mutableStateOf(checkMediaPermission()) }

                val incomingExternal by externalMediaState
                val inPip by isInPipModeState

                LaunchedEffect(incomingExternal) {
                    if (incomingExternal != null) {
                        activeMedia = incomingExternal
                        externalMediaState.value = null
                    }
                }

                fun refreshLibrary() {
                    history = historyStore.loadHistory()
                    if (!checkMediaPermission()) {
                        hasPermission = false
                        return
                    }
                    hasPermission = true
                    scope.launch {
                        isLoading = true
                        videos = MediaScanner.scanVideos(applicationContext)
                        audioFiles = MediaScanner.scanAudio(applicationContext)
                        isLoading = false
                    }
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    hasPermission = checkMediaPermission()
                    if (hasPermission) {
                        refreshLibrary()
                    }
                }

                val openFileLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    if (uri != null) {
                        // Persist read permission so Recent History can reopen the file later
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                        activeMedia = MediaScanner.buildMediaItemFromUri(applicationContext, uri)
                    }
                }

                LaunchedEffect(Unit) {
                    if (hasPermission) {
                        refreshLibrary()
                    }
                }

                val current = activeMedia
                if (current != null) {
                    PlayerScreen(
                        mediaItem = current,
                        historyStore = historyStore,
                        isInPipMode = inPip,
                        onRequestPip = { enterPlayerPip() },
                        onBack = {
                            activeMedia = null
                            history = historyStore.loadHistory()
                        }
                    )
                } else {
                    LibraryScreen(
                        videos = videos,
                        audioFiles = audioFiles,
                        history = history,
                        hasMediaPermission = hasPermission,
                        isLoading = isLoading,
                        onRequestPermission = {
                            permissionLauncher.launch(requiredPermissions())
                        },
                        onRefresh = { refreshLibrary() },
                        onOpenFilePicker = {
                            openFileLauncher.launch(arrayOf("*/*"))
                        },
                        onOpenStreamUrl = { url ->
                            activeMedia = MediaScanner.buildMediaItemFromUri(
                                applicationContext,
                                Uri.parse(url)
                            )
                        },
                        onPlayMedia = { item -> activeMedia = item },
                        onPlayHistory = { entry ->
                            activeMedia = MediaItem(
                                id = "hist_${entry.uriString.hashCode()}",
                                uriString = entry.uriString,
                                title = entry.title,
                                kind = entry.kind,
                                durationMs = entry.durationMs,
                                extension = entry.extension
                            )
                        },
                        onRemoveHistory = { uriString ->
                            historyStore.removeEntry(uriString)
                            history = historyStore.loadHistory()
                        },
                        onClearHistory = {
                            historyStore.clearHistory()
                            history = emptyList()
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipModeState.value = isInPictureInPictureMode
    }

    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val uri = intent.data ?: return
            externalMediaState.value = MediaScanner.buildMediaItemFromUri(
                applicationContext,
                uri,
                intent.type
            )
        }
    }

    private fun enterPlayerPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            }
        }
    }

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun checkMediaPermission(): Boolean {
        return requiredPermissions().any { perm ->
            ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
        }
    }
}
