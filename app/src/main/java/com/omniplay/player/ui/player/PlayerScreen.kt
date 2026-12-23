package com.omniplay.player.ui.player

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.omniplay.player.data.MediaScanner
import com.omniplay.player.data.PlaybackHistoryStore
import com.omniplay.player.model.AspectMode
import com.omniplay.player.model.DecoderMode
import com.omniplay.player.model.MediaItem
import com.omniplay.player.model.MediaKind
import com.omniplay.player.model.TrackInfo
import com.omniplay.player.ui.theme.ElectricCyan
import com.omniplay.player.ui.theme.ErrorCoral
import com.omniplay.player.ui.theme.IndigoAccent
import com.omniplay.player.ui.theme.OutlineSubtle
import com.omniplay.player.ui.theme.SurfaceDark
import com.omniplay.player.ui.theme.SurfaceElevated
import com.omniplay.player.ui.theme.TextPrimary
import com.omniplay.player.ui.theme.TextSecondary
import com.omniplay.player.util.FormatUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class HudMode {
    NONE, BRIGHTNESS, VOLUME, SEEK, DOUBLE_TAP_BACK, DOUBLE_TAP_FORWARD
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    mediaItem: MediaItem,
    historyStore: PlaybackHistoryStore,
    isInPipMode: Boolean,
    onRequestPip: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

    var controlsVisible by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var currentTimeMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(mediaItem.durationMs) }
    var isSeekingSlider by remember { mutableStateOf(false) }
    var sliderPositionMs by remember { mutableFloatStateOf(0f) }

    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var decoderMode by remember { mutableStateOf(DecoderMode.HW) }
    var aspectMode by remember { mutableStateOf(AspectMode.FIT) }
    var isLandscapeForced by remember { mutableStateOf(mediaItem.kind != MediaKind.AUDIO) }
    var audioOnlyMode by remember { mutableStateOf(mediaItem.kind == MediaKind.AUDIO) }

    var audioTracks by remember { mutableStateOf<List<TrackInfo>>(emptyList()) }
    var subtitleTracks by remember { mutableStateOf<List<TrackInfo>>(emptyList()) }
    var mediaInfoLines by remember { mutableStateOf<List<String>>(emptyList()) }

    var showAudioSheet by remember { mutableStateOf(false) }
    var showSubtitleSheet by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showInfoDialog by remember { mutableStateOf(false) }

    var hudMode by remember { mutableStateOf(HudMode.NONE) }
    var hudValue by remember { mutableFloatStateOf(0f) }
    var hudText by remember { mutableStateOf("") }
    var hudNonce by remember { mutableIntStateOf(0) }

    var brightness by remember {
        mutableFloatStateOf(
            activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: 0.5f
        )
    }

    var currentPfd by remember { mutableStateOf<ParcelFileDescriptor?>(null) }
    var currentMedia by remember { mutableStateOf<Media?>(null) }
    var pendingResumeMs by remember { mutableLongStateOf(historyStore.getPosition(mediaItem.uriString)) }
    var hasAppliedInitialResume by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableIntStateOf(0) }

    val libVlc = remember {
        val options = arrayListOf(
            "--audio-time-stretch",
            "--network-caching=1500",
            "--file-caching=1000",
            "--drop-late-frames",
            "--skip-frames",
            "--http-reconnect",
            "--avcodec-fast"
        )
        LibVLC(context.applicationContext, options)
    }

    val mediaPlayer = remember(libVlc) { MediaPlayer(libVlc) }
    val latestItem by rememberUpdatedState(mediaItem)

    fun saveNow(posOverride: Long? = null) {
        val pos = posOverride ?: runCatching { mediaPlayer.time }.getOrDefault(currentTimeMs)
        val dur = runCatching { mediaPlayer.length }.getOrDefault(durationMs).coerceAtLeast(durationMs)
        if (pos > 0L || dur > 0L) {
            historyStore.saveProgress(latestItem, pos, dur)
        }
    }

    fun refreshTracks() {
        val aTracks = runCatching { mediaPlayer.audioTracks }.getOrNull()
        val activeAudio = runCatching { mediaPlayer.audioTrack }.getOrDefault(-1)
        audioTracks = aTracks?.map {
            TrackInfo(
                id = it.id,
                name = it.name.ifBlank { "Track ${it.id}" },
                isSelected = it.id == activeAudio
            )
        } ?: emptyList()

        val sTracks = runCatching { mediaPlayer.spuTracks }.getOrNull()
        val activeSub = runCatching { mediaPlayer.spuTrack }.getOrDefault(-1)
        subtitleTracks = sTracks?.map {
            TrackInfo(
                id = it.id,
                name = it.name.ifBlank { "Subtitle ${it.id}" },
                isSelected = it.id == activeSub
            )
        } ?: emptyList()

        val media = mediaPlayer.media
        if (media != null) {
            val lines = mutableListOf<String>()
            lines.add("Format: ${latestItem.formatBadge}")
            if (latestItem.sizeBytes > 0L) {
                lines.add("Size: ${FormatUtils.formatSize(latestItem.sizeBytes)}")
            }
            lines.add("Decoder: ${decoderMode.label}")
            runCatching {
                for (i in 0 until media.trackCount) {
                    when (val track = media.getTrack(i)) {
                        is IMedia.VideoTrack -> {
                            val fps = if (track.frameRateDen > 0) {
                                String.format("%.2f fps", track.frameRateNum.toFloat() / track.frameRateDen.toFloat())
                            } else ""
                            lines.add("Video: ${track.codec ?: "Unknown"} • ${track.width}×${track.height} $fps".trim())
                        }
                        is IMedia.AudioTrack -> {
                            val ch = if (track.channels > 0) "${track.channels}ch" else ""
                            val rate = if (track.rate > 0) "${track.rate / 1000} kHz" else ""
                            val lang = track.language?.takeIf { it.isNotBlank() } ?: ""
                            lines.add("Audio: ${track.codec ?: "Unknown"} $ch $rate $lang".replace(Regex("\\s+"), " ").trim())
                        }
                        is IMedia.SubtitleTrack -> {
                            val lang = track.language?.takeIf { it.isNotBlank() } ?: "Unknown"
                            lines.add("Subtitle: ${track.codec ?: "Text"} ($lang)")
                        }
                    }
                }
            }
            mediaInfoLines = lines.distinct()
        }
    }

    fun applyAspectMode(mode: AspectMode) {
        aspectMode = mode
        runCatching {
            when (mode) {
                AspectMode.FIT -> {
                    mediaPlayer.aspectRatio = null
                    mediaPlayer.scale = 0f
                    mediaPlayer.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
                }
                AspectMode.FILL -> {
                    mediaPlayer.aspectRatio = null
                    mediaPlayer.scale = 0f
                    mediaPlayer.videoScale = MediaPlayer.ScaleType.SURFACE_FILL
                }
                AspectMode.RATIO_16_9 -> {
                    mediaPlayer.aspectRatio = "16:9"
                    mediaPlayer.scale = 0f
                    mediaPlayer.videoScale = MediaPlayer.ScaleType.SURFACE_16_9
                }
                AspectMode.RATIO_4_3 -> {
                    mediaPlayer.aspectRatio = "4:3"
                    mediaPlayer.scale = 0f
                    mediaPlayer.videoScale = MediaPlayer.ScaleType.SURFACE_4_3
                }
                AspectMode.ORIGINAL -> {
                    mediaPlayer.aspectRatio = null
                    mediaPlayer.scale = 0f
                    mediaPlayer.videoScale = MediaPlayer.ScaleType.SURFACE_ORIGINAL
                }
            }
        }
    }

    fun seekRelative(deltaMs: Long) {
        val dur = durationMs
        val base = runCatching { mediaPlayer.time }.getOrDefault(currentTimeMs)
        val target = if (dur > 0L) (base + deltaMs).coerceIn(0L, dur) else (base + deltaMs).coerceAtLeast(0L)
        runCatching { mediaPlayer.time = target }
        currentTimeMs = target
        hudMode = if (deltaMs < 0) HudMode.DOUBLE_TAP_BACK else HudMode.DOUBLE_TAP_FORWARD
        hudText = if (deltaMs < 0) "${deltaMs / 1000}s" else "+${deltaMs / 1000}s"
        hudNonce++
    }

    // External subtitle picker
    val subtitlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val cachedFile = MediaScanner.copySubtitleToCache(context, uri)
                if (cachedFile != null) {
                    val added = runCatching {
                        mediaPlayer.addSlave(
                            IMedia.Slave.Type.Subtitle,
                            Uri.fromFile(cachedFile),
                            true
                        )
                    }.getOrDefault(false)
                    if (added) {
                        Toast.makeText(context, "Subtitle loaded", Toast.LENGTH_SHORT).show()
                        delay(400)
                        refreshTracks()
                    } else {
                        Toast.makeText(context, "Could not load subtitle", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(context, "Failed to read subtitle file", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Immersive fullscreen + keep screen on + orientation
    DisposableEffect(activity, isLandscapeForced) {
        val window = activity?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val insetsController = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        insetsController?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController?.hide(WindowInsetsCompat.Type.systemBars())

        activity?.requestedOrientation = if (isLandscapeForced) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        onDispose {
            // Keep screen on cleared when leaving player entirely
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.window?.let { win ->
                val controller = WindowCompat.getInsetsController(win, win.decorView)
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Audio focus & headphone unplug receiver
    DisposableEffect(mediaPlayer) {
        var focusRequest: AudioFocusRequest? = null
        val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (mediaPlayer.isPlaying) mediaPlayer.pause()
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            audioManager.requestAudioFocus(focusRequest)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }

        val noisyReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    if (mediaPlayer.isPlaying) mediaPlayer.pause()
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        onDispose {
            runCatching { context.unregisterReceiver(noisyReceiver) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(focusListener)
            }
        }
    }

    // Lifecycle pause/resume (keep playing when entering PiP)
    DisposableEffect(lifecycleOwner, isInPipMode) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !isInPipMode) {
                saveNow()
                runCatching {
                    if (mediaPlayer.isPlaying) mediaPlayer.pause()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Load and play media whenever mediaItem, decoderMode, or reloadKey changes
    LaunchedEffect(mediaItem.uriString, decoderMode, reloadKey) {
        errorMessage = null
        isBuffering = true
        runCatching { mediaPlayer.stop() }
        currentMedia?.release()
        currentMedia = null
        runCatching { currentPfd?.close() }
        currentPfd = null

        val uri = Uri.parse(mediaItem.uriString)
        val createdMedia = try {
            if (FormatUtils.isNetworkScheme(mediaItem.uriString) || uri.scheme == "file") {
                Media(libVlc, uri)
            } else {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                if (pfd != null) {
                    currentPfd = pfd
                    Media(libVlc, pfd.fileDescriptor)
                } else {
                    Media(libVlc, uri)
                }
            }
        } catch (e: Exception) {
            errorMessage = "Unable to open media: ${e.message ?: "Access denied or unsupported path"}"
            isBuffering = false
            return@LaunchedEffect
        }

        when (decoderMode) {
            DecoderMode.HW -> createdMedia.setHWDecoderEnabled(true, false)
            DecoderMode.HW_PLUS -> createdMedia.setHWDecoderEnabled(true, true)
            DecoderMode.SW -> createdMedia.setHWDecoderEnabled(false, false)
        }
        createdMedia.addOption(":network-caching=1500")
        createdMedia.addOption(":file-caching=1000")
        if (audioOnlyMode) {
            createdMedia.addOption(":no-video")
        }

        currentMedia = createdMedia
        mediaPlayer.media = createdMedia
        mediaPlayer.rate = playbackSpeed
        applyAspectMode(aspectMode)
        mediaPlayer.play()
    }

    // Attach VLC event listener
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(mediaPlayer) {
        mediaPlayer.setEventListener { event ->
            mainHandler.post {
                when (event.type) {
                    MediaPlayer.Event.Opening -> {
                        isBuffering = true
                        errorMessage = null
                    }
                    MediaPlayer.Event.Buffering -> {
                        isBuffering = event.buffering < 99.5f && !isPlaying
                    }
                    MediaPlayer.Event.Playing -> {
                        isPlaying = true
                        isBuffering = false
                        errorMessage = null
                        val len = runCatching { mediaPlayer.length }.getOrDefault(0L)
                        if (len > 0L) durationMs = len
                        if (!hasAppliedInitialResume && pendingResumeMs > 2_000L && len > 0L && pendingResumeMs < len - 5_000L) {
                            hasAppliedInitialResume = true
                            runCatching { mediaPlayer.time = pendingResumeMs }
                        }
                        refreshTracks()
                    }
                    MediaPlayer.Event.Paused -> {
                        isPlaying = false
                        isBuffering = false
                    }
                    MediaPlayer.Event.Stopped -> {
                        isPlaying = false
                        isBuffering = false
                    }
                    MediaPlayer.Event.EndReached -> {
                        isPlaying = false
                        isBuffering = false
                        if (durationMs > 0L) {
                            saveNow(durationMs)
                        }
                    }
                    MediaPlayer.Event.TimeChanged -> {
                        if (!isSeekingSlider) {
                            currentTimeMs = event.timeChanged.coerceAtLeast(0L)
                        }
                    }
                    MediaPlayer.Event.LengthChanged -> {
                        if (event.lengthChanged > 0L) {
                            durationMs = event.lengthChanged
                        }
                    }
                    MediaPlayer.Event.ESAdded,
                    MediaPlayer.Event.ESDeleted,
                    MediaPlayer.Event.ESSelected -> {
                        refreshTracks()
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        isPlaying = false
                        isBuffering = false
                        errorMessage = if (decoderMode != DecoderMode.SW) {
                            "Hardware decoder failed for this format. Try switching to SW (Software) decoding."
                        } else {
                            "Unable to play this file or stream. Check that it is accessible and valid."
                        }
                    }
                }
            }
        }
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            saveNow()
            mediaPlayer.setEventListener(null)
            runCatching { mediaPlayer.stop() }
            runCatching { mediaPlayer.detachViews() }
            currentMedia?.release()
            currentMedia = null
            runCatching { currentPfd?.close() }
            currentPfd = null
            mediaPlayer.release()
            libVlc.release()
        }
    }

    // Periodic history save while playing
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            delay(5000)
            saveNow()
        }
    }

    // Auto-hide controls after 4 seconds while playing
    LaunchedEffect(controlsVisible, isPlaying, isLocked, showAudioSheet, showSubtitleSheet, showSpeedSheet, showInfoDialog) {
        if (controlsVisible && isPlaying && !isLocked && !showAudioSheet && !showSubtitleSheet && !showSpeedSheet && !showInfoDialog) {
            delay(4000)
            controlsVisible = false
        }
    }

    // Auto-clear HUD overlay
    LaunchedEffect(hudNonce) {
        if (hudMode != HudMode.NONE) {
            delay(900)
            hudMode = HudMode.NONE
        }
    }

    BackHandler {
        if (isLocked) {
            controlsVisible = true
        } else {
            saveNow()
            onBack()
        }
    }

    // Root container
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // LibVLC video surface (always attached so audio/video pipeline runs cleanly)
        AndroidView(
            factory = { ctx ->
                VLCVideoLayout(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    keepScreenOn = true
                }
            },
            update = { layout ->
                runCatching {
                    if (!mediaPlayer.vlcVout.areViewsAttached()) {
                        mediaPlayer.attachViews(layout, null, true, false)
                    }
                }
            },
            onRelease = {
                runCatching { mediaPlayer.detachViews() }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Audio-only visual backdrop
        if (audioOnlyMode) {
            AudioVisualizerBackdrop(
                title = mediaItem.title,
                artist = mediaItem.artist,
                formatBadge = mediaItem.formatBadge,
                isPlaying = isPlaying
            )
        }

        // Gesture capture layer (hidden during PiP)
        if (!isInPipMode) {
            var dragMode by remember { mutableStateOf(HudMode.NONE) }
            var dragStartPosMs by remember { mutableLongStateOf(0L) }
            var dragTargetPosMs by remember { mutableLongStateOf(0L) }
            var totalDragX by remember { mutableFloatStateOf(0f) }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(isLocked) {
                        detectTapGestures(
                            onTap = {
                                controlsVisible = !controlsVisible
                            },
                            onDoubleTap = { offset ->
                                if (isLocked) return@detectTapGestures
                                val width = size.width.toFloat().coerceAtLeast(1f)
                                if (offset.x < width * 0.4f) {
                                    seekRelative(-10_000L)
                                } else if (offset.x > width * 0.6f) {
                                    seekRelative(10_000L)
                                } else {
                                    if (mediaPlayer.isPlaying) mediaPlayer.pause() else mediaPlayer.play()
                                }
                            }
                        )
                    }
                    .pointerInput(isLocked, durationMs) {
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                if (isLocked) return@detectDragGestures
                                dragMode = HudMode.NONE
                                totalDragX = 0f
                                dragStartPosMs = runCatching { mediaPlayer.time }.getOrDefault(currentTimeMs)
                                dragTargetPosMs = dragStartPosMs
                            },
                            onDragEnd = {
                                if (!isLocked && dragMode == HudMode.SEEK && durationMs > 0L) {
                                    runCatching { mediaPlayer.time = dragTargetPosMs }
                                    currentTimeMs = dragTargetPosMs
                                }
                                dragMode = HudMode.NONE
                            },
                            onDragCancel = { dragMode = HudMode.NONE },
                            onDrag = { change, dragAmount ->
                                if (isLocked) return@detectDragGestures
                                change.consume()
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                val h = size.height.toFloat().coerceAtLeast(1f)
                                if (dragMode == HudMode.NONE) {
                                    dragMode = if (abs(dragAmount.x) > abs(dragAmount.y) * 1.2f && durationMs > 0L) {
                                        HudMode.SEEK
                                    } else if (change.position.x < w / 2f) {
                                        HudMode.BRIGHTNESS
                                    } else {
                                        HudMode.VOLUME
                                    }
                                }
                                when (dragMode) {
                                    HudMode.BRIGHTNESS -> {
                                        val delta = -dragAmount.y / (h * 0.65f)
                                        brightness = (brightness + delta).coerceIn(0.02f, 1f)
                                        activity?.window?.attributes = activity?.window?.attributes?.apply {
                                            screenBrightness = brightness
                                        }
                                        hudMode = HudMode.BRIGHTNESS
                                        hudValue = brightness
                                        hudText = "${(brightness * 100).roundToInt()}%"
                                        hudNonce++
                                    }
                                    HudMode.VOLUME -> {
                                        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                                        val delta = (-dragAmount.y / (h * 0.65f)) * maxVolume
                                        val next = (curVol + delta).coerceIn(0f, maxVolume.toFloat())
                                        // Only apply integer step when changed or store smooth value
                                        val ratio = next / maxVolume
                                        audioManager.setStreamVolume(
                                            AudioManager.STREAM_MUSIC,
                                            next.roundToInt().coerceIn(0, maxVolume),
                                            0
                                        )
                                        hudMode = HudMode.VOLUME
                                        hudValue = ratio
                                        hudText = "${(ratio * 100).roundToInt()}%"
                                        hudNonce++
                                    }
                                    HudMode.SEEK -> {
                                        totalDragX += dragAmount.x
                                        val seekRangeMs = (durationMs.coerceAtMost(180_000L)).coerceAtLeast(30_000L)
                                        val deltaMs = ((totalDragX / w) * seekRangeMs).toLong()
                                        dragTargetPosMs = (dragStartPosMs + deltaMs).coerceIn(0L, durationMs)
                                        val diffSec = (dragTargetPosMs - dragStartPosMs) / 1000L
                                        val sign = if (diffSec >= 0) "+" else ""
                                        hudMode = HudMode.SEEK
                                        hudText = "${FormatUtils.formatDuration(dragTargetPosMs)}  ($sign${diffSec}s)"
                                        hudNonce++
                                    }
                                    else -> Unit
                                }
                            }
                        )
                    }
            )
        }

        // Gesture HUD indicator
        AnimatedVisibility(
            visible = !isInPipMode && hudMode != HudMode.NONE,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(220)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            GestureHud(mode = hudMode, value = hudValue, text = hudText)
        }

        // Buffering indicator
        if (isBuffering && errorMessage == null && !isInPipMode) {
            CircularProgressIndicator(
                color = ElectricCyan,
                strokeWidth = 3.dp,
                modifier = Modifier
                    .size(52.dp)
                    .align(Alignment.Center)
            )
        }

        // Error overlay with quick SW fallback button
        if (errorMessage != null && !isInPipMode) {
            Surface(
                color = SurfaceDark.copy(alpha = 0.94f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = ErrorCoral,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = errorMessage ?: "",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (decoderMode != DecoderMode.SW) {
                            Surface(
                                color = ElectricCyan,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.clickable {
                                    decoderMode = DecoderMode.SW
                                    reloadKey++
                                }
                            ) {
                                Text(
                                    text = "Try SW Decoder",
                                    color = Color(0xFF04131E),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                )
                            }
                        }
                        Surface(
                            color = SurfaceElevated,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.clickable { reloadKey++ }
                        ) {
                            Text(
                                text = "Retry",
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            }
        }

        // Screen lock floating unlock button
        if (isLocked && !isInPipMode) {
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .safeDrawingPadding()
                    .padding(start = 24.dp)
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = CircleShape,
                    modifier = Modifier.clickable { isLocked = false }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LockOpen,
                            contentDescription = "Unlock",
                            tint = ElectricCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Unlock", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Main Player Controls Overlay
        AnimatedVisibility(
            visible = controlsVisible && !isLocked && !isInPipMode,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(220)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Black.copy(alpha = 0.78f),
                                0.28f to Color.Transparent,
                                0.65f to Color.Transparent,
                                1.0f to Color.Black.copy(alpha = 0.86f)
                            )
                        )
                    )
                    .safeDrawingPadding()
            ) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        saveNow()
                        onBack()
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = mediaItem.title,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${mediaItem.formatBadge} • ${decoderMode.label} Decoding",
                            color = ElectricCyan.copy(alpha = 0.9f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    // Decoder switcher pill (HW -> HW+ -> SW)
                    Surface(
                        color = SurfaceElevated.copy(alpha = 0.8f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .clickable {
                                val next = when (decoderMode) {
                                    DecoderMode.HW -> DecoderMode.HW_PLUS
                                    DecoderMode.HW_PLUS -> DecoderMode.SW
                                    DecoderMode.SW -> DecoderMode.HW
                                }
                                pendingResumeMs = runCatching { mediaPlayer.time }.getOrDefault(currentTimeMs)
                                hasAppliedInitialResume = false
                                decoderMode = next
                                Toast.makeText(context, "Decoder: ${next.label}", Toast.LENGTH_SHORT).show()
                            }
                    ) {
                        Text(
                            text = decoderMode.label,
                            color = ElectricCyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                    IconButton(onClick = {
                        refreshTracks()
                        showInfoDialog = true
                    }) {
                        Icon(Icons.Rounded.Info, contentDescription = "Media info", tint = Color.White)
                    }
                    IconButton(onClick = { isLocked = true }) {
                        Icon(Icons.Rounded.Lock, contentDescription = "Lock screen", tint = Color.White)
                    }
                }

                // Center Play / Seek controls
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(32.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.45f),
                        shape = CircleShape,
                        modifier = Modifier
                            .size(56.dp)
                            .clickable { seekRelative(-10_000L) }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Replay10,
                                contentDescription = "Back 10s",
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    Surface(
                        color = ElectricCyan,
                        shape = CircleShape,
                        modifier = Modifier
                            .size(72.dp)
                            .clickable {
                                if (mediaPlayer.isPlaying) {
                                    mediaPlayer.pause()
                                } else {
                                    mediaPlayer.play()
                                }
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color(0xFF04131E),
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }

                    Surface(
                        color = Color.Black.copy(alpha = 0.45f),
                        shape = CircleShape,
                        modifier = Modifier
                            .size(56.dp)
                            .clickable { seekRelative(10_000L) }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Forward10,
                                contentDescription = "Forward 10s",
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }
                }

                // Bottom Controls Bar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val displayPos = if (isSeekingSlider) sliderPositionMs.toLong() else currentTimeMs
                        Text(
                            text = FormatUtils.formatDuration(displayPos),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Slider(
                            value = if (durationMs > 0L) {
                                displayPos.toFloat().coerceIn(0f, durationMs.toFloat())
                            } else 0f,
                            onValueChange = { value ->
                                isSeekingSlider = true
                                sliderPositionMs = value
                            },
                            onValueChangeFinished = {
                                if (durationMs > 0L) {
                                    runCatching { mediaPlayer.time = sliderPositionMs.toLong() }
                                    currentTimeMs = sliderPositionMs.toLong()
                                }
                                isSeekingSlider = false
                            },
                            valueRange = 0f..(durationMs.coerceAtLeast(1L).toFloat()),
                            colors = SliderDefaults.colors(
                                thumbColor = ElectricCyan,
                                activeTrackColor = ElectricCyan,
                                inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp)
                        )
                        Text(
                            text = if (durationMs > 0L) FormatUtils.formatDuration(durationMs) else "LIVE",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ControlChipButton(
                            icon = Icons.Rounded.Audiotrack,
                            label = "Audio",
                            onClick = {
                                refreshTracks()
                                showAudioSheet = true
                            }
                        )
                        ControlChipButton(
                            icon = Icons.Rounded.Subtitles,
                            label = "Subs",
                            onClick = {
                                refreshTracks()
                                showSubtitleSheet = true
                            }
                        )
                        ControlChipButton(
                            icon = Icons.Rounded.Speed,
                            label = "${playbackSpeed}x",
                            onClick = { showSpeedSheet = true }
                        )
                        if (!audioOnlyMode) {
                            ControlChipButton(
                                icon = Icons.Rounded.AspectRatio,
                                label = aspectMode.label,
                                onClick = {
                                    val modes = AspectMode.entries
                                    val next = modes[(modes.indexOf(aspectMode) + 1) % modes.size]
                                    applyAspectMode(next)
                                    Toast.makeText(context, "Aspect: ${next.label}", Toast.LENGTH_SHORT).show()
                                }
                            )
                            ControlChipButton(
                                icon = Icons.Rounded.ScreenRotation,
                                label = "Rotate",
                                onClick = { isLandscapeForced = !isLandscapeForced }
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                ControlChipButton(
                                    icon = Icons.Rounded.PictureInPictureAlt,
                                    label = "PiP",
                                    onClick = onRequestPip
                                )
                            }
                        }
                        ControlChipButton(
                            icon = Icons.Rounded.MusicNote,
                            label = if (audioOnlyMode) "Video" else "Audio Only",
                            onClick = {
                                pendingResumeMs = runCatching { mediaPlayer.time }.getOrDefault(currentTimeMs)
                                hasAppliedInitialResume = false
                                audioOnlyMode = !audioOnlyMode
                                reloadKey++
                            }
                        )
                    }
                }
            }
        }
    }

    // Audio Track Picker Sheet
    if (showAudioSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAudioSheet = false },
            containerColor = SurfaceDark
        ) {
            Text(
                text = "Audio Tracks",
                color = TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            HorizontalDivider(color = OutlineSubtle)
            if (audioTracks.isEmpty()) {
                Text(
                    text = "No selectable audio tracks reported yet.",
                    color = TextSecondary,
                    modifier = Modifier.padding(20.dp)
                )
            } else {
                LazyColumn(modifier = Modifier.padding(bottom = 24.dp)) {
                    items(audioTracks) { track ->
                        TrackRow(
                            name = track.name,
                            selected = track.isSelected,
                            onClick = {
                                runCatching { mediaPlayer.setAudioTrack(track.id) }
                                refreshTracks()
                                showAudioSheet = false
                            }
                        )
                    }
                }
            }
        }
    }

    // Subtitle Picker Sheet
    if (showSubtitleSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSubtitleSheet = false },
            containerColor = SurfaceDark
        ) {
            Text(
                text = "Subtitles",
                color = TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            HorizontalDivider(color = OutlineSubtle)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        showSubtitleSheet = false
                        subtitlePicker.launch(arrayOf("*/*"))
                    }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.UploadFile,
                    contentDescription = null,
                    tint = ElectricCyan
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Load External Subtitle", color = ElectricCyan, fontWeight = FontWeight.SemiBold)
                    Text("SRT, ASS, SSA, VTT, SUB, SMI", color = TextSecondary, fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = OutlineSubtle)
            LazyColumn(modifier = Modifier.padding(bottom = 24.dp)) {
                item {
                    TrackRow(
                        name = "Disable Subtitles",
                        selected = subtitleTracks.none { it.isSelected && it.id != -1 },
                        onClick = {
                            runCatching { mediaPlayer.setSpuTrack(-1) }
                            refreshTracks()
                            showSubtitleSheet = false
                        }
                    )
                }
                items(subtitleTracks.filter { it.id != -1 }) { track ->
                    TrackRow(
                        name = track.name,
                        selected = track.isSelected,
                        onClick = {
                            runCatching { mediaPlayer.setSpuTrack(track.id) }
                            refreshTracks()
                            showSubtitleSheet = false
                        }
                    )
                }
            }
        }
    }

    // Playback Speed Picker Sheet
    if (showSpeedSheet) {
        val speeds = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
        ModalBottomSheet(
            onDismissRequest = { showSpeedSheet = false },
            containerColor = SurfaceDark
        ) {
            Text(
                text = "Playback Speed",
                color = TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            HorizontalDivider(color = OutlineSubtle)
            LazyColumn(modifier = Modifier.padding(bottom = 24.dp)) {
                items(speeds) { speed ->
                    TrackRow(
                        name = if (speed == 1.0f) "1.0x (Normal)" else "${speed}x",
                        selected = playbackSpeed == speed,
                        onClick = {
                            playbackSpeed = speed
                            runCatching { mediaPlayer.rate = speed }
                            showSpeedSheet = false
                        }
                    )
                }
            }
        }
    }

    // Media Info Dialog
    if (showInfoDialog) {
        AlertDialog(
            onDismissRequest = { showInfoDialog = false },
            containerColor = SurfaceDark,
            title = {
                Text("Media Information", color = TextPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = mediaItem.title,
                        color = ElectricCyan,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                    HorizontalDivider(color = OutlineSubtle)
                    if (mediaInfoLines.isEmpty()) {
                        Text("Inspecting streams…", color = TextSecondary, fontSize = 13.sp)
                    } else {
                        mediaInfoLines.forEach { line ->
                            Text(line, color = TextPrimary, fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showInfoDialog = false }) {
                    Text("Close", color = ElectricCyan)
                }
            }
        )
    }
}

@Composable
private fun ControlChipButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color.White,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun TrackRow(
    name: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = name,
            color = if (selected) ElectricCyan else TextPrimary,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Selected",
                tint = ElectricCyan,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun GestureHud(mode: HudMode, value: Float, text: String) {
    Surface(
        color = Color.Black.copy(alpha = 0.72f),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val icon = when (mode) {
                HudMode.BRIGHTNESS -> Icons.Rounded.BrightnessHigh
                HudMode.VOLUME -> Icons.AutoMirrored.Rounded.VolumeUp
                HudMode.DOUBLE_TAP_BACK -> Icons.Rounded.FastRewind
                HudMode.DOUBLE_TAP_FORWARD -> Icons.Rounded.FastForward
                else -> Icons.Rounded.Speed
            }
            Icon(icon, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(30.dp))
            Spacer(Modifier.height(8.dp))
            Text(text = text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (mode == HudMode.BRIGHTNESS || mode == HudMode.VOLUME) {
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color.White.copy(alpha = 0.25f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(value.coerceIn(0f, 1f))
                            .background(ElectricCyan)
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioVisualizerBackdrop(
    title: String,
    artist: String?,
    formatBadge: String,
    isPlaying: Boolean
) {
    val infinite = rememberInfiniteTransition(label = "audioPulse")
    val pulse by infinite.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF172554), Color(0xFF0A0C10)),
                    radius = 1200f
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            Box(
                modifier = Modifier
                    .size((if (isPlaying) 140f * pulse else 140f).dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(listOf(ElectricCyan, IndigoAccent))
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = Color(0xFF04131E),
                    modifier = Modifier.size(64.dp)
                )
            }
            Spacer(Modifier.height(28.dp))
            Text(
                text = title,
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis
            )
            if (!artist.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(text = artist, color = TextSecondary, fontSize = 14.sp)
            }
            Spacer(Modifier.height(10.dp))
            Surface(
                color = ElectricCyan.copy(alpha = 0.16f),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = formatBadge,
                    color = ElectricCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }
    }
}
