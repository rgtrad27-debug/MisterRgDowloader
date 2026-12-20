# Mister Download (Android)

Android version of the **Mister Download Manager** browser extension (v0.6.0).

## Build
1. **Android Studio**: open this folder, let it sync (Gradle 8.9 / JDK 17), Run ▶ or Build > Build APK.
2. **No Android Studio**: push this folder to a GitHub repo → Actions → "Build APK" → download the artifact `MisterDownload-debug-apk`.

Requires Android 10+ (minSdk 29).

## Extension → Android map
| Extension | Android |
|---|---|
| Captures downloads, cancels the browser's | In-app browser takes `DownloadListener` downloads |
| Hands the download to the desktop app (native messaging) | Built-in engine: 4 connections, pause/resume, queue, retry, notification |
| Rules: file types, sites, addresses, min size, pause on site | Settings + "This page" sheet; reason shown when left to the system |
| Right-click: download link / all links / selected links | Long-press link, ⋮ menu, share sheet ("Download with Mister Download") |
| Link grabber | Checklist dialog |
| Media on this page (webRequest sniffing, HLS/DASH, DRM/live) | `shouldInterceptRequest` sniffer + manifest probe |
| Download button over videos + qualities/audio/filters/subtitles/part | `assets/mdm.js` overlay + yt-dlp lookup sheet |
| Images on this page (size/type filters) | "This page" → Find images |
| Popup Downloads tab (search, filters, actions) | Downloads tab |
| Another MDM (server): api/pair, add, list, act, forget | Settings → Send downloads to (certificate pinned by fingerprint) |
| Proxy | Settings → Proxy (downloads, yt-dlp and WebView) |
| Torrents / magnet | Handed to an installed torrent app |

## Notes
- yt-dlp is bundled via youtubedl-android (GPL-3.0). Update the dependency version when sites change.
- Files are saved in Downloads/MisterDownload.
