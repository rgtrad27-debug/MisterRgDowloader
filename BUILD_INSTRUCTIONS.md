# Mister Download — build

This repository is structured as a Gradle Android project at its root.

## GitHub Actions

1. Upload/commit the contents of this folder to the repository's `main` branch (not the enclosing folder itself).
2. Open **Actions → Build Mister RG Downloader APK**.
3. Run **Build Mister RG Downloader APK** with **Run workflow**, or push a commit to `main`/`master`.
4. When the run succeeds, download the `Mister-RG-Downloader-debug-apk` artifact. It contains `app-debug.apk`.

Build configuration retained from the supplied source: Android Gradle Plugin 8.5.2, Kotlin 1.9.24, compile/target SDK 34, min SDK 29, Gradle 8.9, and yt-dlp Android 0.17.4.

A successful workflow run and a non-empty APK artifact are required before calling the app compiled. HTTP 403, unsupported extractors, protected streams, or a remote host's billing/configuration errors are runtime/site issues and are not proof of a build failure.
