# BingeLib Extensions — Architecture & Developer Guide

## 1. Repository Layout
```
BingeLib-Extensions/
├── core/                  # Shared Android library (common utilities, network/OkHttp helpers, base classes)
├── extensions-lib/        # BingeLib / Aniyomi-compatible source-api stubs (AnimeHttpSource, SAnime, SEpisode, Video)
├── compiler/              # Annotation/build-time helpers
├── lib/                   # Reusable extractor & crypto libraries (e.g. dood-extractor, streamwish, vidhide, etc.)
├── lib-multisrc/          # Shared multi-site source templates (e.g. animestream, dopeflix, zorotheme)
├── src/<lang>/<name>/     # Individual extension modules (e.g. src/en/anizone, src/all/torrentio)
├── template/              # Starter template for scaffolding new extensions
├── gradle/build-logic/    # Convention plugins (Android app/library, Spotless, APK packaging)
└── settings.gradle.kts    # Dynamically discovers all modules in lib/, lib-multisrc/, and src/<lang>/<name>/
```

## 2. How Extensions Work at Runtime
1. **Separate `.apk` Plugins:** Each directory under `src/<lang>/<ext>/` builds into a standalone Android `.apk` with `eu.kanade.tachiyomi.animeextension` metadata in its `AndroidManifest.xml`.
2. **Discovery & Loading:** BingeLib scans installed packages for the extension feature/metadata, loads the extension's `DexClassLoader` into the app process, and instantiates its `AnimeSource` / `AnimeCatalogueSource` / `AnimeSourceFactory`.
3. **Catalog & Playback Flow:**
   - `getPopularAnime(page)` / `getLatestUpdates(page)` / `getSearchAnime(page, query, filters)` -> returns `AnimesPage(List<SAnime>, hasNextPage)` used by BingeLib's **Discover**, **Browse**, and **Global Search**.
   - `getAnimeDetails(anime)` -> returns full metadata (`title`, `thumbnail_url`, `description`, `genre`, `status`).
   - `getEpisodeList(anime)` -> returns `List<SEpisode>`.
   - `getVideoList(episode)` -> resolves stream/download URLs (`List<Video>`) using `lib/` extractors.

## 3. Building & Updating Extensions
### Build a Single Extension APK
```bash
./gradlew :src:en:anizone:assembleDebug
# Output: src/en/anizone/build/outputs/apk/debug/*.apk
```

### Build Release APK
```bash
./gradlew :src:en:anizone:assembleRelease
```

### Fast Local Development
In `settings.gradle.kts`, comment out `loadAllIndividualExtensions()` and uncomment:
```kotlin
loadIndividualExtension("en", "anizone")
```
to load only the extension you are actively editing.

### Code Formatting
```bash
./gradlew spotlessCheck
./gradlew spotlessApply
```
