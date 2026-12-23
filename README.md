# KMBS Video Player

A feature-packed Android all-format video and audio player built with **Kotlin**, **Jetpack Compose**, **Material 3**, and **libVLC 3.7.0**.

## Download & Install
1. Open the **Releases** section of this repository.
2. Download `KMBS-Video-Player-v1.0.0-debug.apk` onto your Android phone (Android 7.0 / API 24 or higher).
3. Tap the downloaded APK and allow *Install unknown apps* if prompted.

## Supported Formats
Powered by `libVLC` (FFmpeg bundled):
- **Video:** MKV, MP4, AVI, MOV, WMV, FLV, WebM, TS, M2TS, MTS, VOB, RMVB, DivX, 3GP, OGV (H.264, H.265/HEVC, AV1, VP9, MPEG-2/4, etc.)
- **Audio:** MP3, FLAC, AAC, AC3, E-AC3, DTS, TrueHD, Opus, OGG, WAV, M4A, WMA, APE, MKA
- **Subtitles:** Embedded tracks + external files (`.srt`, `.ass`, `.ssa`, `.vtt`, `.sub`, `.smi`)
- **Streaming:** HTTP/HTTPS, HLS (`.m3u8`), DASH (`.mpd`), RTSP, RTMP, UDP, MMS, SMB, FTP, SFTP, DLNA/UPnP

## Features
- **Library & Folder Browsing:** Videos, Folders (grouped by directory with Play/Shuffle folder), Audio, Search, Sort, and Continue Watching
- **Built-in Queue, Playlists & Shuffle:** Custom user playlists, playback queue sheet, Previous/Next buttons, Repeat (`Off`/`All`/`One`), and **Shuffle** everywhere (Library, Folders, Playlists, Google Drive, Network, and Player)
- **Google Drive Integration:**
  - Zero-setup **Pick from Google Drive App** (multi-file selection + Shuffle)
  - **Saved Drive Links** streamer (extracts file IDs automatically)
  - **Drive REST API v3 Folder Browser** (optional OAuth Access Token or API Key for browsing private/public Drive folders with Play All & Shuffle)
- **Network Shares, DLNA & Casting:**
  - Live **UPnP/DLNA/LAN** server discovery (`MediaDiscoverer`)
  - Saved **SMB / FTP / SFTP / HTTP / NFS** server bookmarks with username/password browsing
  - Live **Chromecast / Renderer** casting (`RendererDiscoverer`) + Android System Cast / Miracast shortcut
- **Audio Equalizer & 200% Volume Boost:** Native libVLC 10-band equalizer with presets, pre-amp, and software volume boost up to 200%
- **Background Play & Notification Controls:** Foreground `PlaybackService` with `MediaSessionCompat` controls (Previous, Play/Pause, Next, Stop) and mini Now-Playing bar
- **MX Player-style Custom Aspect Ratio & Pinch-to-Zoom:** `Fit`, `Crop`, `Stretch`, `100%`, `16:9`, `16:10`, `4:3`, `2:1`, `21:9`, `2.39:1`, `5:4`, custom `W:H` sliders, scale slider (`50%–300%`), plus two-finger pinch-to-zoom & pan (`1.0x–5.0x`)
- **A-B Loop & Sleep Timer:** Loop between custom points `A` and `B`; sleep timer (`5–120 min` or end of track) with live countdown
- **HW / HW+ / SW Decoding Switcher:** Hardware decoding with automatic fallback prompt to FFmpeg software decoding
- **Touch Gestures & Controls:** Single tap controls, double tap ±10s seek, vertical swipe brightness / volume boost, horizontal swipe scrub, speed (`0.25x–3.0x`), orientation lock, screen lock, PiP (Android 8+), audio-only mode, track/external subtitle pickers, media info dialog, and headphone-unplug auto-pause

## Build From Source
Requirements: JDK 17+, Android SDK (API 35), Gradle 8.8+ (or Android Studio).

```bash
gradle assembleDebug
```
