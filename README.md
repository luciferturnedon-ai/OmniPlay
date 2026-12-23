# OmniPlay

A modern Android all-format video and audio player built with **Kotlin**, **Jetpack Compose**, **Material 3**, and **libVLC 3.7.0**.

## Download & Install
1. Open the **Releases** section of this repository.
2. Download `OmniPlay-v1.0.0-debug.apk` onto your Android phone (Android 7.0 / API 24 or higher).
3. Tap the downloaded APK and allow *Install unknown apps* if prompted.

## Supported Formats
Powered by `libVLC` (FFmpeg bundled):
- **Video:** MKV, MP4, AVI, MOV, WMV, FLV, WebM, TS, M2TS, MTS, VOB, RMVB, DivX, 3GP, OGV (H.264, H.265/HEVC, AV1, VP9, MPEG-2/4, etc.)
- **Audio:** MP3, FLAC, AAC, AC3, E-AC3, DTS, TrueHD, Opus, OGG, WAV, M4A, WMA, APE, MKA
- **Subtitles:** Embedded tracks + external files (`.srt`, `.ass`, `.ssa`, `.vtt`, `.sub`, `.smi`)
- **Streaming:** HTTP/HTTPS, HLS (`.m3u8`), DASH (`.mpd`), RTSP, RTMP, UDP, MMS

## Features
- **Hardware / Software decoding switcher** (`HW` / `HW+` / `SW`) with fallback prompt on decoder failure
- **Touch gestures:**
  - Single tap: toggle controls
  - Double tap left / right: seek −10s / +10s
  - Vertical swipe left / right: brightness / volume HUD
  - Horizontal swipe: scrub timeline with preview
- **Controls:** Audio & subtitle track selector, external subtitle loader, playback speed (`0.25x`–`3.0x`), aspect ratio (`Fit`, `Fill`, `16:9`, `4:3`, `Original`), orientation toggle, screen lock, Picture-in-Picture (Android 8+), audio-only mode, media info dialog, audio focus, and headphone-unplug auto-pause
- **Library:** Videos, Audio, and Recent tabs with Continue Watching, search, sorting, saved resume positions, `Open Any File` SAF picker, and `ACTION_VIEW` intent filters

## Build From Source
Requirements: JDK 17+, Android SDK (API 35), Gradle 8.8+ (or Android Studio).

```bash
gradle assembleDebug
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.
