# MIT OCW Android App

A fast, native-feeling Kotlin Android application wrapping [MIT OpenCourseWare](https://ocw.mit.edu/) (`https://ocw.mit.edu/`).

## Download APK

Go to the [**Releases**](../../releases/latest) page to download the latest installable Android APK (`MIT-OCW-v1.0.0.apk`).

## Features

- **Core WebView**: Full-screen hardware-accelerated `WebView` with JavaScript, DOM storage, smooth scrolling, wide viewport, and pinch-to-zoom (no intrusive on-screen zoom buttons).
- **Direct File Downloads**: `DownloadListener` wired to Android `DownloadManager` for PDFs, lecture notes, and ZIP course packages with Scoped Storage (Android 10+) and legacy API ≤ 28 permission handling.
- **Fullscreen Video Playback**: Custom `WebChromeClient` (`onShowCustomView` / `onHideCustomView`) supporting fullscreen landscape lecture videos with immersive system bars.
- **Smart Link Routing**: Keeps all `ocw.mit.edu` links inside the app; opens external links in MIT Crimson-themed Chrome Custom Tabs (or the default browser).
- **Native UX**:
  - `OnBackPressedDispatcher` (exits fullscreen video → WebView history → double-tap exit)
  - Pull-to-refresh (`SwipeRefreshLayout`)
  - Sleek top horizontal loading `ProgressBar` (`#A31F34`)
  - Clean offline fallback screen with a **Retry** button
  - MIT Crimson (`#A31F34`) branding and adaptive launcher icon

## Build from Source

```bash
# Debug APK
gradle assembleDebug

# Signed Release APK (after creating keystore.properties)
gradle assembleRelease
```

APK output location:
- Debug: `app/build/outputs/apk/debug/app-debug.apk`
- Release: `app/build/outputs/apk/release/app-release.apk`
