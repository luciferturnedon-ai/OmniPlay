package com.omniplay.player.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.AssetFileDescriptor
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import com.omniplay.player.data.EqualizerStore
import com.omniplay.player.data.PlaybackHistoryStore
import com.omniplay.player.model.AspectMode
import com.omniplay.player.model.DecoderMode
import com.omniplay.player.model.EqualizerState
import com.omniplay.player.model.MediaItem
import com.omniplay.player.model.RepeatMode
import com.omniplay.player.model.TrackInfo
import com.omniplay.player.util.FormatUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.RendererDiscoverer
import org.videolan.libvlc.RendererItem
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.FileDescriptor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

data class PlaybackUiState(
    val currentItem: MediaItem? = null,
    val queue: List<MediaItem> = emptyList(),
    val currentIndex: Int = -1,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val bufferingPercent: Int = 0,
    val errorMessage: String? = null,
    val currentTimeMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val decoderMode: DecoderMode = DecoderMode.HW,
    val aspectMode: AspectMode = AspectMode.FIT,
    val customAspectWidth: Float = 16f,
    val customAspectHeight: Float = 9f,
    val customScalePercent: Float = 100f,
    val audioOnlyMode: Boolean = false,
    val backgroundPlayEnabled: Boolean = true,
    val audioTracks: List<TrackInfo> = emptyList(),
    val subtitleTracks: List<TrackInfo> = emptyList(),
    val mediaInfoLines: List<String> = emptyList(),
    val equalizer: EqualizerState = EqualizerState(),
    val loopAMs: Long? = null,
    val loopBMs: Long? = null,
    val sleepRemainingSec: Long? = null,
    val sleepEndOfTrack: Boolean = false,
    val castDevices: List<String> = emptyList(),
    val activeCastName: String? = null
)

object PlayerEngine {
    private val mainHandler = Handler(Looper.getMainLooper())

    // Dedicated single-threaded executor for ALL blocking native libVLC & ContentResolver fd calls.
    // Guarantees the Android UI thread is NEVER blocked (eliminates ANR popups even on slow Google Drive / 4K streams).
    private val vlcExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KMBS-VLC-Engine").apply { priority = Thread.NORM_PRIORITY + 1 }
    }
    // Separate executor for I/O persistence (history JSON, equalizer prefs, closing old fds).
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KMBS-IO").apply { isDaemon = true }
    }

    // Incremented on every new load request so slow/stale Drive opens bail out cleanly without blocking or overwriting.
    private val loadGeneration = AtomicLong(0L)
    private val lastServiceUpdateMs = AtomicLong(0L)
    private val lastTrackRefreshMs = AtomicLong(0L)

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var historyStore: PlaybackHistoryStore? = null
    @Volatile
    private var eqStore: EqualizerStore? = null

    @Volatile
    private var _libVlc: LibVLC? = null
    @Volatile
    private var _mediaPlayer: MediaPlayer? = null
    private var currentPfd: ParcelFileDescriptor? = null
    private var currentAfd: AssetFileDescriptor? = null
    private var currentMedia: Media? = null
    @Volatile
    private var attachedLayout: VLCVideoLayout? = null

    private var originalQueue: List<MediaItem> = emptyList()
    @Volatile
    private var pendingResumeMs: Long = 0L
    @Volatile
    private var hasAppliedInitialResume: Boolean = false

    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var noisyReceiverRegistered = false

    private val rendererDiscoverers = mutableListOf<RendererDiscoverer>()
    private val rendererItems = mutableMapOf<String, RendererItem>()

    private var sleepDeadlineMs: Long? = null
    private val sleepTicker = object : Runnable {
        override fun run() {
            val deadline = sleepDeadlineMs ?: return
            val remainingSec = ((deadline - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            if (remainingSec <= 0L) {
                sleepDeadlineMs = null
                _state.update { it.copy(sleepRemainingSec = null) }
                pause()
            } else {
                _state.update { it.copy(sleepRemainingSec = remainingSec) }
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pause()
            }
        }
    }

    /**
     * Lightweight, non-blocking context bootstrap safe to call from Activity.onCreate().
     * Initializes native LibVLC asynchronously on vlcExecutor so startup never stutters.
     */
    fun initAsync(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (audioManager == null) {
            audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        }
        ioExecutor.execute {
            if (historyStore == null) historyStore = PlaybackHistoryStore(ctx)
            if (eqStore == null) {
                val store = EqualizerStore(ctx)
                eqStore = store
                val savedEq = store.load()
                _state.update { it.copy(equalizer = savedEq) }
            }
        }
        vlcExecutor.execute {
            ensureInitializedInternal(ctx)
        }
    }

    /**
     * Ensures LibVLC & MediaPlayer exist. Safe to call from background threads (like NetworkBrowser).
     * Avoid calling synchronously on the main thread when avoidable.
     */
    fun ensureInitialized(context: Context): LibVLC {
        val ctx = context.applicationContext
        appContext = ctx
        if (audioManager == null) {
            audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        }
        if (historyStore == null) historyStore = PlaybackHistoryStore(ctx)
        if (eqStore == null) {
            val store = EqualizerStore(ctx)
            eqStore = store
            _state.update { it.copy(equalizer = store.load()) }
        }
        return ensureInitializedInternal(ctx)
    }

    @Synchronized
    private fun ensureInitializedInternal(ctx: Context): LibVLC {
        if (_libVlc == null) {
            // Tuned for smooth 4K (H.264 / HEVC / 10-bit / AV1 / VP9) and Google Drive / Wi-Fi streaming
            val options = arrayListOf(
                "--codec=mediacodec_ndk,mediacodec_jni,all",
                "--mediacodec-dr",
                "--avcodec-threads=0",
                "--audio-time-stretch",
                "--network-caching=4000",
                "--file-caching=2500",
                "--live-caching=2500",
                "--clock-jitter=0",
                "--clock-synchro=0",
                "--drop-late-frames",
                "--skip-frames",
                "--http-reconnect"
            )
            _libVlc = LibVLC(ctx, options)
        }
        if (_mediaPlayer == null) {
            val mp = MediaPlayer(_libVlc!!)
            mp.setEventListener { event ->
                handleVlcEvent(event)
            }
            _mediaPlayer = mp
            val eq = _state.value.equalizer
            applyEqualizerInternal(mp, eq)
        }
        return _libVlc!!
    }

    fun getPresetNames(context: Context): List<String> {
        ensureInitialized(context)
        val count = runCatching { MediaPlayer.Equalizer.getPresetCount() }.getOrDefault(0)
        return (0 until count).map { idx ->
            runCatching { MediaPlayer.Equalizer.getPresetName(idx) }.getOrDefault("Preset $idx")
        }
    }

    fun getBandFrequencies(): List<Float> {
        val count = runCatching { MediaPlayer.Equalizer.getBandCount() }.getOrDefault(10)
        return (0 until count).map { idx ->
            runCatching { MediaPlayer.Equalizer.getBandFrequency(idx) }.getOrDefault(0f)
        }
    }

    fun attachVideoLayout(layout: VLCVideoLayout) {
        if (attachedLayout === layout) return
        attachedLayout = layout
        mainHandler.post {
            val mp = _mediaPlayer ?: run {
                val ctx = appContext ?: return@post
                vlcExecutor.execute {
                    ensureInitializedInternal(ctx)
                    mainHandler.post {
                        if (attachedLayout === layout) {
                            attachVideoLayoutInternal(layout)
                        }
                    }
                }
                return@post
            }
            attachVideoLayoutInternal(layout, mp)
        }
    }

    private fun attachVideoLayoutInternal(layout: VLCVideoLayout, mp: MediaPlayer? = _mediaPlayer) {
        val player = mp ?: return
        runCatching {
            if (player.vlcVout.areViewsAttached()) {
                player.detachViews()
            }
            // useTextureView = false keeps the hardware SurfaceView overlay path (essential for smooth 4K!)
            player.attachViews(layout, null, true, false)
        }
    }

    fun detachVideoLayout(layout: VLCVideoLayout? = null) {
        if (layout == null || attachedLayout === layout) {
            attachedLayout = null
            runCatching { _mediaPlayer?.detachViews() }
        }
    }

    fun playQueue(
        context: Context,
        items: List<MediaItem>,
        startIndex: Int = 0,
        shuffle: Boolean = false
    ) {
        if (items.isEmpty()) return
        val ctx = context.applicationContext
        appContext = ctx
        originalQueue = items
        val queue = if (shuffle) {
            val chosen = items.getOrNull(startIndex)
            val rest = items.filterIndexed { i, _ -> i != startIndex }.shuffled(Random.Default)
            if (chosen != null && startIndex in items.indices) listOf(chosen) + rest else items.shuffled(Random.Default)
        } else {
            items
        }
        val idx = if (shuffle) 0 else startIndex.coerceIn(queue.indices)
        _state.update {
            it.copy(
                queue = queue,
                currentIndex = idx,
                shuffleEnabled = shuffle
            )
        }
        loadAndPlayAsync(ctx, queue[idx], resetLoop = true)
    }

    /**
     * Updates titles/metadata of queued items after async Google Drive / SAF resolution finishes,
     * without interrupting active playback!
     */
    fun updateQueueMetadata(resolvedItems: List<MediaItem>) {
        if (resolvedItems.isEmpty()) return
        val byUri = resolvedItems.associateBy { it.uriString }
        originalQueue = originalQueue.map { existing ->
            val r = byUri[existing.uriString] ?: return@map existing
            existing.copy(
                title = r.title.ifBlank { existing.title },
                extension = r.extension.ifBlank { existing.extension },
                mimeType = r.mimeType ?: existing.mimeType,
                kind = r.kind,
                sourceLabel = r.sourceLabel ?: existing.sourceLabel
            )
        }
        _state.update { cur ->
            val updatedQueue = cur.queue.map { existing ->
                val r = byUri[existing.uriString] ?: return@map existing
                existing.copy(
                    title = r.title.ifBlank { existing.title },
                    extension = r.extension.ifBlank { existing.extension },
                    mimeType = r.mimeType ?: existing.mimeType,
                    kind = r.kind,
                    sourceLabel = r.sourceLabel ?: existing.sourceLabel
                )
            }
            val updatedCurrent = cur.currentItem?.let { c ->
                val r = byUri[c.uriString] ?: return@let c
                c.copy(
                    title = r.title.ifBlank { c.title },
                    extension = r.extension.ifBlank { c.extension },
                    mimeType = r.mimeType ?: c.mimeType,
                    kind = r.kind,
                    sourceLabel = r.sourceLabel ?: c.sourceLabel
                )
            }
            cur.copy(queue = updatedQueue, currentItem = updatedCurrent)
        }
    }

    fun playSingle(context: Context, item: MediaItem) {
        playQueue(context, listOf(item), 0, shuffle = false)
    }

    fun jumpToQueueIndex(context: Context, index: Int) {
        val q = _state.value.queue
        if (index !in q.indices) return
        saveCurrentProgress()
        _state.update { it.copy(currentIndex = index) }
        loadAndPlayAsync(context.applicationContext, q[index], resetLoop = true)
    }

    fun removeFromQueue(index: Int) {
        val cur = _state.value
        if (index !in cur.queue.indices) return
        val newQueue = cur.queue.toMutableList().apply { removeAt(index) }
        val newIdx = when {
            newQueue.isEmpty() -> -1
            index < cur.currentIndex -> cur.currentIndex - 1
            index == cur.currentIndex -> cur.currentIndex.coerceAtMost(newQueue.lastIndex)
            else -> cur.currentIndex
        }
        _state.update { it.copy(queue = newQueue, currentIndex = newIdx) }
    }

    fun toggleShuffle() {
        val cur = _state.value
        val nextShuffle = !cur.shuffleEnabled
        val currentItem = cur.currentItem
        if (cur.queue.size <= 1) {
            _state.update { it.copy(shuffleEnabled = nextShuffle) }
            return
        }
        val newQueue = if (nextShuffle) {
            val rest = cur.queue.filter { it.uriString != currentItem?.uriString }.shuffled(Random.Default)
            if (currentItem != null) listOf(currentItem) + rest else cur.queue.shuffled(Random.Default)
        } else {
            if (originalQueue.isNotEmpty()) originalQueue else cur.queue
        }
        val newIdx = currentItem?.let { item ->
            newQueue.indexOfFirst { it.uriString == item.uriString }.takeIf { it >= 0 }
        } ?: 0
        _state.update { it.copy(shuffleEnabled = nextShuffle, queue = newQueue, currentIndex = newIdx) }
    }

    fun shuffleQueueNow() {
        val cur = _state.value
        if (cur.queue.size <= 1) return
        val currentItem = cur.currentItem
        val rest = cur.queue.filter { it.uriString != currentItem?.uriString }.shuffled(Random.Default)
        val newQueue = if (currentItem != null) listOf(currentItem) + rest else cur.queue.shuffled(Random.Default)
        _state.update { it.copy(shuffleEnabled = true, queue = newQueue, currentIndex = 0) }
    }

    fun cycleRepeatMode() {
        val modes = RepeatMode.entries
        val next = modes[(modes.indexOf(_state.value.repeatMode) + 1) % modes.size]
        _state.update { it.copy(repeatMode = next) }
    }

    fun playNext(context: Context? = appContext, fromEndOfTrack: Boolean = false) {
        val ctx = context?.applicationContext ?: return
        val cur = _state.value
        if (cur.queue.isEmpty()) return

        if (fromEndOfTrack && cur.sleepEndOfTrack) {
            _state.update { it.copy(sleepEndOfTrack = false) }
            pause()
            return
        }

        if (fromEndOfTrack && cur.repeatMode == RepeatMode.ONE) {
            seekTo(0L)
            play()
            return
        }

        val nextIdx = cur.currentIndex + 1
        if (nextIdx < cur.queue.size) {
            saveCurrentProgress()
            _state.update { it.copy(currentIndex = nextIdx) }
            loadAndPlayAsync(ctx, cur.queue[nextIdx], resetLoop = true)
        } else if (cur.repeatMode == RepeatMode.ALL && cur.queue.isNotEmpty()) {
            saveCurrentProgress()
            _state.update { it.copy(currentIndex = 0) }
            loadAndPlayAsync(ctx, cur.queue[0], resetLoop = true)
        }
    }

    fun playPrevious(context: Context? = appContext) {
        val ctx = context?.applicationContext ?: return
        val cur = _state.value
        if (cur.queue.isEmpty()) return
        if (cur.currentTimeMs > 4_000L) {
            seekTo(0L)
            return
        }
        val prevIdx = if (cur.currentIndex - 1 >= 0) cur.currentIndex - 1 else cur.queue.lastIndex
        saveCurrentProgress()
        _state.update { it.copy(currentIndex = prevIdx) }
        loadAndPlayAsync(ctx, cur.queue[prevIdx], resetLoop = true)
    }

    private fun isCloudDriveUri(uriString: String): Boolean {
        return uriString.contains("com.google.android.apps.docs", ignoreCase = true) ||
            uriString.contains("drive.google.com", ignoreCase = true) ||
            uriString.contains("drive.usercontent.google.com", ignoreCase = true) ||
            uriString.contains("googleapis.com/drive", ignoreCase = true)
    }

    /**
     * Opens and plays a media item COMPLETELY off the main thread.
     * Prevents ANRs when Google Drive or network providers take seconds to open a file descriptor.
     */
    private fun loadAndPlayAsync(
        context: Context,
        item: MediaItem,
        resetLoop: Boolean = false,
        resumeOverrideMs: Long? = null
    ) {
        val gen = loadGeneration.incrementAndGet()

        // Immediate UI state update — zero blocking!
        _state.update {
            it.copy(
                currentItem = item,
                isBuffering = true,
                bufferingPercent = 0,
                errorMessage = null,
                currentTimeMs = resumeOverrideMs ?: 0L,
                durationMs = item.durationMs,
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
                mediaInfoLines = emptyList(),
                loopAMs = if (resetLoop) null else it.loopAMs,
                loopBMs = if (resetLoop) null else it.loopBMs
            )
        }

        mainHandler.post { requestAudioFocusAndReceiver(context) }

        vlcExecutor.execute {
            if (loadGeneration.get() != gen) return@execute

            val libVlc = ensureInitializedInternal(context)
            val mp = _mediaPlayer ?: return@execute

            if (historyStore == null) historyStore = PlaybackHistoryStore(context)
            pendingResumeMs = resumeOverrideMs ?: (historyStore?.getPosition(item.uriString) ?: 0L)
            hasAppliedInitialResume = false

            // Safely tear down previous media & file descriptors off the UI thread
            runCatching { mp.stop() }
            val oldMedia = currentMedia
            val oldPfd = currentPfd
            val oldAfd = currentAfd
            currentMedia = null
            currentPfd = null
            currentAfd = null
            if (oldMedia != null || oldPfd != null || oldAfd != null) {
                ioExecutor.execute {
                    runCatching { oldMedia?.release() }
                    runCatching { oldPfd?.close() }
                    runCatching { oldAfd?.close() }
                }
            }

            if (loadGeneration.get() != gen) return@execute

            val uri = Uri.parse(item.uriString)
            var openedPfd: ParcelFileDescriptor? = null
            var openedAfd: AssetFileDescriptor? = null
            val media: Media? = try {
                when {
                    FormatUtils.isNetworkScheme(item.uriString) || uri.scheme == "file" -> {
                        Media(libVlc, uri)
                    }
                    else -> {
                        // Try AssetFileDescriptor first (handles Google Drive proxy/cloud files more gracefully on newer Android),
                        // then fall back to ParcelFileDescriptor, then raw Uri.
                        val afd = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r") }.getOrNull()
                        val fd: FileDescriptor? = if (afd != null) {
                            openedAfd = afd
                            afd.fileDescriptor
                        } else {
                            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                            openedPfd = pfd
                            pfd?.fileDescriptor
                        }
                        if (fd != null) {
                            Media(libVlc, fd)
                        } else {
                            Media(libVlc, uri)
                        }
                    }
                }
            } catch (e: Exception) {
                runCatching { openedPfd?.close() }
                runCatching { openedAfd?.close() }
                if (loadGeneration.get() == gen) {
                    _state.update {
                        it.copy(
                            isBuffering = false,
                            isPlaying = false,
                            errorMessage = "Unable to open media: ${e.message ?: "Access denied or cloud file unavailable"}"
                        )
                    }
                }
                return@execute
            }

            if (media == null || loadGeneration.get() != gen) {
                runCatching { media?.release() }
                runCatching { openedPfd?.close() }
                runCatching { openedAfd?.close() }
                return@execute
            }

            currentPfd = openedPfd
            currentAfd = openedAfd
            currentMedia = media

            val snapshot = _state.value
            val isDriveOrNet = isCloudDriveUri(item.uriString) || FormatUtils.isNetworkScheme(item.uriString)

            // Decoder & 4K tuning
            when (snapshot.decoderMode) {
                DecoderMode.HW -> {
                    media.setHWDecoderEnabled(true, false)
                    media.addOption(":mediacodec-dr")
                }
                DecoderMode.HW_PLUS -> {
                    media.setHWDecoderEnabled(true, true)
                    media.addOption(":mediacodec-dr")
                }
                DecoderMode.SW -> {
                    media.setHWDecoderEnabled(false, false)
                    media.addOption(":avcodec-threads=0")
                }
            }

            // Larger caching for 4K and Google Drive / network files to prevent stuttering
            if (isDriveOrNet) {
                media.addOption(":network-caching=5000")
                media.addOption(":file-caching=4000")
                media.addOption(":live-caching=3500")
            } else {
                media.addOption(":network-caching=3500")
                media.addOption(":file-caching=2000")
            }
            media.addOption(":clock-jitter=0")
            media.addOption(":clock-synchro=0")
            media.addOption(":drop-late-frames")
            media.addOption(":skip-frames")

            if (snapshot.audioOnlyMode) {
                media.addOption(":no-video")
            }
            item.vlcOptions.forEach { media.addOption(it) }

            if (loadGeneration.get() != gen) return@execute

            mp.media = media
            mp.rate = snapshot.playbackSpeed
            applyAspectAndScaleInternal(mp, snapshot)
            mp.volume = snapshot.equalizer.volumeBoostPercent.coerceIn(0, 200)
            mp.play()

            // Ensure video layout is attached on main thread if a surface is ready
            attachedLayout?.let { layout ->
                mainHandler.post {
                    if (attachedLayout === layout && !mp.vlcVout.areViewsAttached()) {
                        attachVideoLayoutInternal(layout, mp)
                    }
                }
            }
            notifyService(context, force = true)
        }
    }

    fun reloadCurrent(context: Context = appContext!!) {
        val item = _state.value.currentItem ?: return
        val pos = _state.value.currentTimeMs
        loadAndPlayAsync(context.applicationContext, item, resetLoop = false, resumeOverrideMs = pos)
    }

    fun togglePlayPause() {
        val ctx = appContext
        vlcExecutor.execute {
            val mp = _mediaPlayer ?: return@execute
            if (mp.isPlaying) {
                saveCurrentProgressAsync()
                runCatching { mp.pause() }
            } else {
                if (ctx != null) mainHandler.post { requestAudioFocusAndReceiver(ctx) }
                runCatching { mp.play() }
            }
            if (ctx != null) notifyService(ctx, force = true)
        }
    }

    fun play() {
        val ctx = appContext
        if (ctx != null) mainHandler.post { requestAudioFocusAndReceiver(ctx) }
        vlcExecutor.execute {
            runCatching { _mediaPlayer?.play() }
            if (ctx != null) notifyService(ctx, force = true)
        }
    }

    fun pause() {
        saveCurrentProgress()
        vlcExecutor.execute {
            runCatching { _mediaPlayer?.pause() }
            appContext?.let { notifyService(it, force = true) }
        }
    }

    fun stop() {
        loadGeneration.incrementAndGet()
        saveCurrentProgress()
        clearSleepTimer()
        _state.update { it.copy(isPlaying = false, isBuffering = false, bufferingPercent = 0) }
        vlcExecutor.execute {
            runCatching { _mediaPlayer?.stop() }
            val oldMedia = currentMedia
            val oldPfd = currentPfd
            val oldAfd = currentAfd
            currentMedia = null
            currentPfd = null
            currentAfd = null
            ioExecutor.execute {
                runCatching { oldMedia?.release() }
                runCatching { oldPfd?.close() }
                runCatching { oldAfd?.close() }
            }
        }
        appContext?.let { PlaybackService.stopService(it) }
    }

    fun seekTo(positionMs: Long, updateNotification: Boolean = false) {
        val dur = _state.value.durationMs
        val target = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        _state.update { it.copy(currentTimeMs = target) }
        vlcExecutor.execute {
            runCatching { _mediaPlayer?.time = target }
            if (updateNotification) {
                appContext?.let { notifyService(it, force = false) }
            }
        }
    }

    fun seekRelative(deltaMs: Long) {
        val target = _state.value.currentTimeMs + deltaMs
        seekTo(target, updateNotification = true)
    }

    fun setPlaybackSpeed(speed: Float) {
        _state.update { it.copy(playbackSpeed = speed) }
        vlcExecutor.execute {
            runCatching { _mediaPlayer?.rate = speed }
        }
    }

    fun setDecoderMode(context: Context, mode: DecoderMode) {
        _state.update { it.copy(decoderMode = mode) }
        reloadCurrent(context)
    }

    fun setAudioOnlyMode(context: Context, enabled: Boolean) {
        _state.update { it.copy(audioOnlyMode = enabled) }
        reloadCurrent(context)
    }

    fun setBackgroundPlayEnabled(enabled: Boolean) {
        _state.update { it.copy(backgroundPlayEnabled = enabled) }
    }

    fun setAudioTrack(id: Int) {
        vlcExecutor.execute {
            runCatching { _mediaPlayer?.setAudioTrack(id) }
            refreshTracksInternal()
        }
    }

    fun setSubtitleTrack(id: Int) {
        vlcExecutor.execute {
            runCatching { _mediaPlayer?.setSpuTrack(id) }
            refreshTracksInternal()
        }
    }

    fun addExternalSubtitle(uri: Uri): Boolean {
        val mp = _mediaPlayer ?: return false
        val ok = runCatching {
            mp.addSlave(IMedia.Slave.Type.Subtitle, uri, true)
        }.getOrDefault(false)
        if (ok) {
            mainHandler.postDelayed({ refreshTracks() }, 400L)
        }
        return ok
    }

    fun setAspectConfig(
        mode: AspectMode,
        customW: Float = _state.value.customAspectWidth,
        customH: Float = _state.value.customAspectHeight,
        scalePercent: Float = _state.value.customScalePercent
    ) {
        _state.update {
            it.copy(
                aspectMode = mode,
                customAspectWidth = customW.coerceIn(1f, 32f),
                customAspectHeight = customH.coerceIn(1f, 32f),
                customScalePercent = scalePercent.coerceIn(50f, 300f)
            )
        }
        val snapshot = _state.value
        vlcExecutor.execute {
            val mp = _mediaPlayer ?: return@execute
            applyAspectAndScaleInternal(mp, snapshot)
        }
    }

    private fun applyAspectAndScaleInternal(mp: MediaPlayer, s: PlaybackUiState) {
        runCatching {
            when (s.aspectMode) {
                AspectMode.FIT -> {
                    mp.aspectRatio = null
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
                }
                AspectMode.FILL -> {
                    mp.aspectRatio = null
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_FILL
                }
                AspectMode.STRETCH -> {
                    mp.aspectRatio = null
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                }
                AspectMode.ORIGINAL -> {
                    mp.aspectRatio = null
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_ORIGINAL
                }
                AspectMode.RATIO_16_9 -> {
                    mp.aspectRatio = "16:9"
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_16_9
                }
                AspectMode.RATIO_16_10 -> {
                    mp.aspectRatio = "16:10"
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_16_10
                }
                AspectMode.RATIO_4_3 -> {
                    mp.aspectRatio = "4:3"
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_4_3
                }
                AspectMode.RATIO_2_1 -> {
                    mp.aspectRatio = "2:1"
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_2_1
                }
                AspectMode.RATIO_21_9 -> {
                    mp.aspectRatio = "21:9"
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_235_1
                }
                AspectMode.RATIO_239_1 -> {
                    mp.aspectRatio = "239:100"
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_239_1
                }
                AspectMode.RATIO_5_4 -> {
                    mp.aspectRatio = "5:4"
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_5_4
                }
                AspectMode.CUSTOM -> {
                    val w = s.customAspectWidth.toInt().coerceAtLeast(1)
                    val h = s.customAspectHeight.toInt().coerceAtLeast(1)
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
                    mp.aspectRatio = "$w:$h"
                }
            }
            mp.scale = if (kotlin.math.abs(s.customScalePercent - 100f) < 1f) 0f else (s.customScalePercent / 100f)
        }
    }

    fun applyEqualizer(eqState: EqualizerState, persist: Boolean = true) {
        val clamped = eqState.copy(
            preAmp = eqState.preAmp.coerceIn(-20f, 20f),
            volumeBoostPercent = eqState.volumeBoostPercent.coerceIn(0, 200)
        )
        _state.update { it.copy(equalizer = clamped) }
        if (persist) {
            ioExecutor.execute { eqStore?.save(clamped) }
        }
        vlcExecutor.execute {
            val mp = _mediaPlayer ?: return@execute
            applyEqualizerInternal(mp, clamped)
        }
    }

    private fun applyEqualizerInternal(mp: MediaPlayer, eqState: EqualizerState) {
        runCatching {
            mp.volume = eqState.volumeBoostPercent.coerceIn(0, 200)
            if (!eqState.enabled) {
                mp.setEqualizer(null)
            } else {
                val eq = MediaPlayer.Equalizer.create()
                eq.preAmp = eqState.preAmp
                val bandCount = MediaPlayer.Equalizer.getBandCount()
                for (i in 0 until bandCount) {
                    val amp = eqState.bands.getOrElse(i) { 0f }.coerceIn(-20f, 20f)
                    eq.setAmp(i, amp)
                }
                mp.setEqualizer(eq)
            }
        }
    }

    fun setVolumeBoost(percent: Int, persist: Boolean = true) {
        applyEqualizer(_state.value.equalizer.copy(volumeBoostPercent = percent.coerceIn(0, 200)), persist = persist)
    }

    fun selectEqPreset(presetIndex: Int) {
        vlcExecutor.execute {
            val count = runCatching { MediaPlayer.Equalizer.getBandCount() }.getOrDefault(10)
            if (presetIndex < 0) {
                applyEqualizer(
                    _state.value.equalizer.copy(
                        enabled = false,
                        presetIndex = -1,
                        preAmp = 0f,
                        bands = List(count) { 0f }
                    )
                )
                return@execute
            }
            val preset = runCatching { MediaPlayer.Equalizer.createFromPreset(presetIndex) }.getOrNull() ?: return@execute
            val bands = List(count) { i -> preset.getAmp(i) }
            applyEqualizer(
                _state.value.equalizer.copy(
                    enabled = true,
                    presetIndex = presetIndex,
                    preAmp = preset.preAmp,
                    bands = bands
                )
            )
        }
    }

    fun setLoopA() {
        val t = _state.value.currentTimeMs
        _state.update { it.copy(loopAMs = t, loopBMs = it.loopBMs?.takeIf { b -> b > t }) }
    }

    fun setLoopB() {
        val t = _state.value.currentTimeMs
        val a = _state.value.loopAMs ?: 0L
        if (t > a + 500L) {
            _state.update { it.copy(loopAMs = a, loopBMs = t) }
        }
    }

    fun clearAbLoop() {
        _state.update { it.copy(loopAMs = null, loopBMs = null) }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        mainHandler.removeCallbacks(sleepTicker)
        if (minutes <= 0) {
            sleepDeadlineMs = null
            _state.update { it.copy(sleepRemainingSec = null, sleepEndOfTrack = false) }
            return
        }
        sleepDeadlineMs = System.currentTimeMillis() + minutes * 60_000L
        _state.update { it.copy(sleepEndOfTrack = false, sleepRemainingSec = minutes * 60L) }
        mainHandler.post(sleepTicker)
    }

    fun setSleepEndOfTrack(enabled: Boolean) {
        mainHandler.removeCallbacks(sleepTicker)
        sleepDeadlineMs = null
        _state.update { it.copy(sleepRemainingSec = null, sleepEndOfTrack = enabled) }
    }

    fun clearSleepTimer() {
        mainHandler.removeCallbacks(sleepTicker)
        sleepDeadlineMs = null
        _state.update { it.copy(sleepRemainingSec = null, sleepEndOfTrack = false) }
    }

    fun startCastDiscovery(context: Context) {
        val ctx = context.applicationContext
        vlcExecutor.execute {
            val libVlc = ensureInitializedInternal(ctx)
            stopCastDiscoveryInternal()
            val descriptions = runCatching { RendererDiscoverer.list(libVlc) }.getOrNull() ?: return@execute
            for (desc in descriptions) {
                val discoverer = RendererDiscoverer(libVlc, desc.name)
                discoverer.setEventListener { event ->
                    val item = event.item ?: return@setEventListener
                    when (event.type) {
                        RendererDiscoverer.Event.ItemAdded -> {
                            rendererItems[item.displayName] = item
                            _state.update { it.copy(castDevices = rendererItems.keys.sorted()) }
                        }
                        RendererDiscoverer.Event.ItemDeleted -> {
                            rendererItems.remove(item.displayName)
                            _state.update { it.copy(castDevices = rendererItems.keys.sorted()) }
                        }
                    }
                }
                if (runCatching { discoverer.start() }.getOrDefault(false)) {
                    rendererDiscoverers.add(discoverer)
                }
            }
        }
    }

    fun stopCastDiscovery() {
        vlcExecutor.execute { stopCastDiscoveryInternal() }
    }

    private fun stopCastDiscoveryInternal() {
        rendererDiscoverers.forEach { d ->
            runCatching { d.stop() }
            runCatching { d.release() }
        }
        rendererDiscoverers.clear()
    }

    fun connectCastDevice(deviceName: String?) {
        vlcExecutor.execute {
            val mp = _mediaPlayer ?: return@execute
            if (deviceName == null) {
                runCatching { mp.setRenderer(null) }
                _state.update { it.copy(activeCastName = null) }
                appContext?.let { notifyService(it, force = true) }
                return@execute
            }
            val item = rendererItems[deviceName] ?: return@execute
            val res = runCatching { mp.setRenderer(item) }.getOrDefault(-1)
            if (res == 0) {
                _state.update { it.copy(activeCastName = deviceName) }
                appContext?.let { notifyService(it, force = true) }
            }
        }
    }

    fun refreshTracks() {
        val now = System.currentTimeMillis()
        if (now - lastTrackRefreshMs.get() < 250L) return
        lastTrackRefreshMs.set(now)
        vlcExecutor.execute { refreshTracksInternal() }
    }

    private fun refreshTracksInternal() {
        val mp = _mediaPlayer ?: return
        val aTracks = runCatching { mp.audioTracks }.getOrNull()
        val activeAudio = runCatching { mp.audioTrack }.getOrDefault(-1)
        val audioList = aTracks?.map {
            TrackInfo(it.id, it.name.ifBlank { "Track ${it.id}" }, it.id == activeAudio)
        } ?: emptyList()

        val sTracks = runCatching { mp.spuTracks }.getOrNull()
        val activeSub = runCatching { mp.spuTrack }.getOrDefault(-1)
        val subList = sTracks?.map {
            TrackInfo(it.id, it.name.ifBlank { "Subtitle ${it.id}" }, it.id == activeSub)
        } ?: emptyList()

        val curItem = _state.value.currentItem
        val lines = mutableListOf<String>()
        if (curItem != null) {
            lines.add("Format: ${curItem.formatBadge}")
            if (curItem.sizeBytes > 0L) lines.add("Size: ${FormatUtils.formatSize(curItem.sizeBytes)}")
        }
        lines.add("Decoder: ${_state.value.decoderMode.label}")
        val media = mp.media
        if (media != null) {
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
        }
        _state.update {
            it.copy(
                audioTracks = audioList,
                subtitleTracks = subList,
                mediaInfoLines = lines.distinct()
            )
        }
    }

    fun saveCurrentProgress(posOverride: Long? = null) {
        saveCurrentProgressAsync(posOverride)
    }

    private fun saveCurrentProgressAsync(posOverride: Long? = null) {
        val snapshot = _state.value
        val item = snapshot.currentItem ?: return
        val pos = posOverride ?: snapshot.currentTimeMs
        val dur = snapshot.durationMs
        if (pos <= 0L && dur <= 0L) return
        ioExecutor.execute {
            val ctx = appContext
            if (historyStore == null && ctx != null) historyStore = PlaybackHistoryStore(ctx)
            historyStore?.saveProgress(item, pos, dur)
        }
    }

    private fun notifyService(context: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastServiceUpdateMs.get() < 1200L) return
        lastServiceUpdateMs.set(now)
        PlaybackService.startOrUpdate(context)
    }

    /**
     * Runs on libVLC's native callback thread — ONLY does lock-free StateFlow updates or dispatches to executors!
     * Never blocks the Android main thread.
     */
    private fun handleVlcEvent(event: MediaPlayer.Event) {
        val cur = _state.value
        when (event.type) {
            MediaPlayer.Event.Opening -> {
                _state.update { it.copy(isBuffering = true, bufferingPercent = 0, errorMessage = null) }
            }
            MediaPlayer.Event.Buffering -> {
                val pct = event.buffering.toInt().coerceIn(0, 100)
                _state.update {
                    it.copy(
                        isBuffering = pct < 100,
                        bufferingPercent = pct
                    )
                }
            }
            MediaPlayer.Event.Playing -> {
                _state.update {
                    it.copy(isPlaying = true, isBuffering = false, bufferingPercent = 100, errorMessage = null)
                }
                vlcExecutor.execute {
                    val mp = _mediaPlayer ?: return@execute
                    val len = runCatching { mp.length }.getOrDefault(0L)
                    val finalDur = if (len > 0L) len else _state.value.durationMs
                    if (finalDur > 0L) {
                        _state.update { it.copy(durationMs = finalDur) }
                    }
                    if (!hasAppliedInitialResume && pendingResumeMs > 2_000L && finalDur > 0L && pendingResumeMs < finalDur - 5_000L) {
                        hasAppliedInitialResume = true
                        runCatching { mp.time = pendingResumeMs }
                    }
                    runCatching { mp.volume = _state.value.equalizer.volumeBoostPercent.coerceIn(0, 200) }
                    refreshTracksInternal()
                }
                appContext?.let { notifyService(it, force = true) }
            }
            MediaPlayer.Event.Paused -> {
                _state.update { it.copy(isPlaying = false, isBuffering = false) }
                appContext?.let { notifyService(it, force = true) }
            }
            MediaPlayer.Event.Stopped -> {
                _state.update { it.copy(isPlaying = false, isBuffering = false, bufferingPercent = 0) }
            }
            MediaPlayer.Event.EndReached -> {
                _state.update { it.copy(isPlaying = false, isBuffering = false) }
                if (cur.durationMs > 0L) saveCurrentProgressAsync(cur.durationMs)
                mainHandler.post {
                    val s = _state.value
                    if (s.queue.size > 1 || s.repeatMode != RepeatMode.OFF || s.sleepEndOfTrack) {
                        playNext(appContext, fromEndOfTrack = true)
                    } else {
                        appContext?.let { notifyService(it, force = true) }
                    }
                }
            }
            MediaPlayer.Event.TimeChanged -> {
                val t = event.timeChanged.coerceAtLeast(0L)
                _state.update { it.copy(currentTimeMs = t) }
                val a = _state.value.loopAMs
                val b = _state.value.loopBMs
                if (a != null && b != null && t >= b) {
                    vlcExecutor.execute { runCatching { _mediaPlayer?.time = a } }
                }
            }
            MediaPlayer.Event.LengthChanged -> {
                if (event.lengthChanged > 0L) {
                    _state.update { it.copy(durationMs = event.lengthChanged) }
                }
            }
            MediaPlayer.Event.ESAdded,
            MediaPlayer.Event.ESDeleted,
            MediaPlayer.Event.ESSelected -> refreshTracks()
            MediaPlayer.Event.EncounteredError -> {
                val msg = if (_state.value.decoderMode != DecoderMode.SW) {
                    "Hardware decoder failed for this format. Try switching to SW (Software) decoding."
                } else {
                    "Unable to play this file or stream. Check access, credentials, or URL."
                }
                _state.update { it.copy(isPlaying = false, isBuffering = false, errorMessage = msg) }
                appContext?.let { notifyService(it, force = true) }
            }
        }
    }

    private fun requestAudioFocusAndReceiver(context: Context) {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
            }
            am.requestAudioFocus(focusRequest!!)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        if (!noisyReceiverRegistered) {
            ContextCompat.registerReceiver(
                context,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyReceiverRegistered = true
        }
    }
}
