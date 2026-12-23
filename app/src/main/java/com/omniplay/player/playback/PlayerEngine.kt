package com.omniplay.player.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import kotlin.random.Random

data class PlaybackUiState(
    val currentItem: MediaItem? = null,
    val queue: List<MediaItem> = emptyList(),
    val currentIndex: Int = -1,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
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
    private var appContext: Context? = null
    private var historyStore: PlaybackHistoryStore? = null
    private var eqStore: EqualizerStore? = null

    private var _libVlc: LibVLC? = null
    private var _mediaPlayer: MediaPlayer? = null
    private var currentPfd: ParcelFileDescriptor? = null
    private var currentMedia: Media? = null
    private var attachedLayout: VLCVideoLayout? = null

    private var originalQueue: List<MediaItem> = emptyList()
    private var pendingResumeMs: Long = 0L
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

    private val focusHelperReady: Boolean
        get() = audioManager != null

    fun ensureInitialized(context: Context): LibVLC {
        val ctx = context.applicationContext
        appContext = ctx
        if (historyStore == null) historyStore = PlaybackHistoryStore(ctx)
        if (eqStore == null) {
            eqStore = EqualizerStore(ctx)
            _state.update { it.copy(equalizer = eqStore!!.load()) }
        }
        if (audioManager == null) {
            audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        }
        if (_libVlc == null) {
            val options = arrayListOf(
                "--audio-time-stretch",
                "--network-caching=1800",
                "--file-caching=1000",
                "--drop-late-frames",
                "--skip-frames",
                "--http-reconnect",
                "--avcodec-fast"
            )
            _libVlc = LibVLC(ctx, options)
        }
        if (_mediaPlayer == null) {
            val mp = MediaPlayer(_libVlc!!)
            mp.setEventListener { event ->
                mainHandler.post { handleVlcEvent(event) }
            }
            _mediaPlayer = mp
            applyEqualizer(_state.value.equalizer, persist = false)
        }
        return _libVlc!!
    }

    fun getMediaPlayer(context: Context): MediaPlayer {
        ensureInitialized(context)
        return _mediaPlayer!!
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
        val mp = _mediaPlayer ?: return
        if (attachedLayout !== layout || !mp.vlcVout.areViewsAttached()) {
            runCatching {
                if (mp.vlcVout.areViewsAttached()) mp.detachViews()
                mp.attachViews(layout, null, true, false)
                attachedLayout = layout
            }
        }
    }

    fun detachVideoLayout(layout: VLCVideoLayout? = null) {
        val mp = _mediaPlayer ?: return
        if (layout == null || attachedLayout === layout) {
            runCatching { mp.detachViews() }
            attachedLayout = null
        }
    }

    fun playQueue(
        context: Context,
        items: List<MediaItem>,
        startIndex: Int = 0,
        shuffle: Boolean = false
    ) {
        if (items.isEmpty()) return
        ensureInitialized(context)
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
        loadAndPlay(context, queue[idx], resetLoop = true)
    }

    fun playSingle(context: Context, item: MediaItem) {
        playQueue(context, listOf(item), 0, shuffle = false)
    }

    fun jumpToQueueIndex(context: Context, index: Int) {
        val q = _state.value.queue
        if (index !in q.indices) return
        saveCurrentProgress()
        _state.update { it.copy(currentIndex = index) }
        loadAndPlay(context, q[index], resetLoop = true)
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
            val base = if (originalQueue.isNotEmpty()) originalQueue else cur.queue
            base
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
        val ctx = context ?: return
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
            loadAndPlay(ctx, cur.queue[nextIdx], resetLoop = true)
        } else if (cur.repeatMode == RepeatMode.ALL && cur.queue.isNotEmpty()) {
            saveCurrentProgress()
            _state.update { it.copy(currentIndex = 0) }
            loadAndPlay(ctx, cur.queue[0], resetLoop = true)
        }
    }

    fun playPrevious(context: Context? = appContext) {
        val ctx = context ?: return
        val cur = _state.value
        if (cur.queue.isEmpty()) return
        if (cur.currentTimeMs > 4_000L) {
            seekTo(0L)
            return
        }
        val prevIdx = if (cur.currentIndex - 1 >= 0) cur.currentIndex - 1 else cur.queue.lastIndex
        saveCurrentProgress()
        _state.update { it.copy(currentIndex = prevIdx) }
        loadAndPlay(ctx, cur.queue[prevIdx], resetLoop = true)
    }

    private fun loadAndPlay(
        context: Context,
        item: MediaItem,
        resetLoop: Boolean = false,
        resumeOverrideMs: Long? = null
    ) {
        val libVlc = ensureInitialized(context)
        val mp = _mediaPlayer ?: return

        requestAudioFocusAndReceiver(context)
        runCatching { mp.stop() }
        currentMedia?.release()
        currentMedia = null
        runCatching { currentPfd?.close() }
        currentPfd = null

        pendingResumeMs = resumeOverrideMs ?: (historyStore?.getPosition(item.uriString) ?: 0L)
        hasAppliedInitialResume = false

        _state.update {
            it.copy(
                currentItem = item,
                isBuffering = true,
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

        val uri = Uri.parse(item.uriString)
        val media = try {
            if (FormatUtils.isNetworkScheme(item.uriString) || uri.scheme == "file") {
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
            _state.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = false,
                    errorMessage = "Unable to open media: ${e.message ?: "Access denied"}"
                )
            }
            return
        }

        when (_state.value.decoderMode) {
            DecoderMode.HW -> media.setHWDecoderEnabled(true, false)
            DecoderMode.HW_PLUS -> media.setHWDecoderEnabled(true, true)
            DecoderMode.SW -> media.setHWDecoderEnabled(false, false)
        }
        media.addOption(":network-caching=1800")
        media.addOption(":file-caching=1000")
        if (_state.value.audioOnlyMode) {
            media.addOption(":no-video")
        }
        item.vlcOptions.forEach { media.addOption(it) }

        currentMedia = media
        mp.media = media
        mp.rate = _state.value.playbackSpeed
        applyAspectAndScaleInternal()
        mp.volume = _state.value.equalizer.volumeBoostPercent.coerceIn(0, 200)
        mp.play()

        PlaybackService.startOrUpdate(context)
    }

    fun reloadCurrent(context: Context = appContext!!) {
        val item = _state.value.currentItem ?: return
        val pos = runCatching { _mediaPlayer?.time }.getOrNull() ?: _state.value.currentTimeMs
        loadAndPlay(context, item, resetLoop = false, resumeOverrideMs = pos)
    }

    fun togglePlayPause() {
        val mp = _mediaPlayer ?: return
        if (mp.isPlaying) {
            pause()
        } else {
            play()
        }
    }

    fun play() {
        val ctx = appContext
        if (ctx != null) requestAudioFocusAndReceiver(ctx)
        runCatching { _mediaPlayer?.play() }
        if (ctx != null) PlaybackService.startOrUpdate(ctx)
    }

    fun pause() {
        saveCurrentProgress()
        runCatching { _mediaPlayer?.pause() }
        appContext?.let { PlaybackService.startOrUpdate(it) }
    }

    fun stop() {
        saveCurrentProgress()
        runCatching { _mediaPlayer?.stop() }
        clearSleepTimer()
        _state.update { it.copy(isPlaying = false, isBuffering = false) }
        appContext?.let { PlaybackService.stopService(it) }
    }

    fun seekTo(positionMs: Long) {
        val dur = _state.value.durationMs
        val target = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        runCatching { _mediaPlayer?.time = target }
        _state.update { it.copy(currentTimeMs = target) }
        appContext?.let { PlaybackService.startOrUpdate(it) }
    }

    fun seekRelative(deltaMs: Long) {
        val base = runCatching { _mediaPlayer?.time }.getOrNull() ?: _state.value.currentTimeMs
        seekTo(base + deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        runCatching { _mediaPlayer?.rate = speed }
        _state.update { it.copy(playbackSpeed = speed) }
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
        runCatching { _mediaPlayer?.setAudioTrack(id) }
        refreshTracks()
    }

    fun setSubtitleTrack(id: Int) {
        runCatching { _mediaPlayer?.setSpuTrack(id) }
        refreshTracks()
    }

    fun addExternalSubtitle(uri: Uri): Boolean {
        val ok = runCatching {
            _mediaPlayer?.addSlave(IMedia.Slave.Type.Subtitle, uri, true) ?: false
        }.getOrDefault(false)
        if (ok) {
            mainHandler.postDelayed({ refreshTracks() }, 400L)
        }
        return ok
    }

    // MX Player-style aspect ratio & scale control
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
        applyAspectAndScaleInternal()
    }

    private fun applyAspectAndScaleInternal() {
        val mp = _mediaPlayer ?: return
        val s = _state.value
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

    // Equalizer & Volume Boost (0%..200%)
    fun applyEqualizer(eqState: EqualizerState, persist: Boolean = true) {
        val clamped = eqState.copy(
            preAmp = eqState.preAmp.coerceIn(-20f, 20f),
            volumeBoostPercent = eqState.volumeBoostPercent.coerceIn(0, 200)
        )
        _state.update { it.copy(equalizer = clamped) }
        if (persist) eqStore?.save(clamped)

        val mp = _mediaPlayer ?: return
        runCatching {
            mp.volume = clamped.volumeBoostPercent
            if (!clamped.enabled) {
                mp.setEqualizer(null)
            } else {
                val eq = MediaPlayer.Equalizer.create()
                eq.preAmp = clamped.preAmp
                val bandCount = MediaPlayer.Equalizer.getBandCount()
                for (i in 0 until bandCount) {
                    val amp = clamped.bands.getOrElse(i) { 0f }.coerceIn(-20f, 20f)
                    eq.setAmp(i, amp)
                }
                mp.setEqualizer(eq)
            }
        }
    }

    fun setVolumeBoost(percent: Int) {
        applyEqualizer(_state.value.equalizer.copy(volumeBoostPercent = percent.coerceIn(0, 200)))
    }

    fun selectEqPreset(presetIndex: Int) {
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
            return
        }
        val preset = runCatching { MediaPlayer.Equalizer.createFromPreset(presetIndex) }.getOrNull() ?: return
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

    // A-B Loop
    fun setLoopA() {
        val t = runCatching { _mediaPlayer?.time }.getOrNull() ?: _state.value.currentTimeMs
        _state.update { it.copy(loopAMs = t, loopBMs = it.loopBMs?.takeIf { b -> b > t }) }
    }

    fun setLoopB() {
        val t = runCatching { _mediaPlayer?.time }.getOrNull() ?: _state.value.currentTimeMs
        val a = _state.value.loopAMs ?: 0L
        if (t > a + 500L) {
            _state.update { it.copy(loopAMs = a, loopBMs = t) }
        }
    }

    fun clearAbLoop() {
        _state.update { it.copy(loopAMs = null, loopBMs = null) }
    }

    // Sleep Timer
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

    // Chromecast / Renderer Discovery & Casting
    fun startCastDiscovery(context: Context) {
        val libVlc = ensureInitialized(context)
        stopCastDiscovery()
        val descriptions = runCatching { RendererDiscoverer.list(libVlc) }.getOrNull() ?: return
        for (desc in descriptions) {
            val discoverer = RendererDiscoverer(libVlc, desc.name)
            discoverer.setEventListener { event ->
                mainHandler.post {
                    val item = event.item ?: return@post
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
            }
            if (runCatching { discoverer.start() }.getOrDefault(false)) {
                rendererDiscoverers.add(discoverer)
            }
        }
    }

    fun stopCastDiscovery() {
        rendererDiscoverers.forEach { d ->
            runCatching { d.stop() }
            runCatching { d.release() }
        }
        rendererDiscoverers.clear()
    }

    fun connectCastDevice(deviceName: String?) {
        val mp = _mediaPlayer ?: return
        if (deviceName == null) {
            runCatching { mp.setRenderer(null) }
            _state.update { it.copy(activeCastName = null) }
            return
        }
        val item = rendererItems[deviceName] ?: return
        val res = runCatching { mp.setRenderer(item) }.getOrDefault(-1)
        if (res == 0) {
            _state.update { it.copy(activeCastName = deviceName) }
        }
    }

    fun refreshTracks() {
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
        val item = _state.value.currentItem ?: return
        val pos = posOverride ?: runCatching { _mediaPlayer?.time }.getOrNull() ?: _state.value.currentTimeMs
        val dur = runCatching { _mediaPlayer?.length }.getOrNull()?.takeIf { it > 0L } ?: _state.value.durationMs
        if (pos > 0L || dur > 0L) {
            historyStore?.saveProgress(item, pos, dur)
        }
    }

    private fun handleVlcEvent(event: MediaPlayer.Event) {
        val cur = _state.value
        when (event.type) {
            MediaPlayer.Event.Opening -> {
                _state.update { it.copy(isBuffering = true, errorMessage = null) }
            }
            MediaPlayer.Event.Buffering -> {
                _state.update { it.copy(isBuffering = event.buffering < 99.5f && !it.isPlaying) }
            }
            MediaPlayer.Event.Playing -> {
                val len = runCatching { _mediaPlayer?.length }.getOrDefault(0L) ?: 0L
                val finalDur = if (len > 0L) len else cur.durationMs
                _state.update {
                    it.copy(isPlaying = true, isBuffering = false, errorMessage = null, durationMs = finalDur)
                }
                if (!hasAppliedInitialResume && pendingResumeMs > 2_000L && finalDur > 0L && pendingResumeMs < finalDur - 5_000L) {
                    hasAppliedInitialResume = true
                    runCatching { _mediaPlayer?.time = pendingResumeMs }
                }
                runCatching { _mediaPlayer?.volume = cur.equalizer.volumeBoostPercent }
                refreshTracks()
                appContext?.let { PlaybackService.startOrUpdate(it) }
            }
            MediaPlayer.Event.Paused -> {
                _state.update { it.copy(isPlaying = false, isBuffering = false) }
                appContext?.let { PlaybackService.startOrUpdate(it) }
            }
            MediaPlayer.Event.Stopped -> {
                _state.update { it.copy(isPlaying = false, isBuffering = false) }
            }
            MediaPlayer.Event.EndReached -> {
                _state.update { it.copy(isPlaying = false, isBuffering = false) }
                if (cur.durationMs > 0L) saveCurrentProgress(cur.durationMs)
                if (cur.queue.size > 1 || cur.repeatMode != RepeatMode.OFF || cur.sleepEndOfTrack) {
                    playNext(appContext, fromEndOfTrack = true)
                } else {
                    appContext?.let { PlaybackService.startOrUpdate(it) }
                }
            }
            MediaPlayer.Event.TimeChanged -> {
                val t = event.timeChanged.coerceAtLeast(0L)
                _state.update { it.copy(currentTimeMs = t) }
                val a = _state.value.loopAMs
                val b = _state.value.loopBMs
                if (a != null && b != null && t >= b) {
                    runCatching { _mediaPlayer?.time = a }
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
                appContext?.let { PlaybackService.startOrUpdate(it) }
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
