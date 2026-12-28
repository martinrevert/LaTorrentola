# Architecture & Technical Specifications — La Torrentola 🏗️⚡

Comprehensive technical documentation covering the system architecture, design patterns, media pipelines, networking engines, audio transcoding, hybrid persistence, security models, and formal workflows of **La Torrentola**.

---

## 📑 Table of Contents
1. [System Architecture Overview](#1-system-architecture-overview)
2. [Tech Stack & Toolchain](#2-tech-stack--toolchain)
3. [Setup, Build & Testing Guidelines](#3-setup-build--testing-guidelines)
4. [UI Architecture & Surface Design](#4-ui-architecture--surface-design)
5. [Core Subsystems](#5-core-subsystems)
   - [5.1 Dual-Catalog Engine (Movies & TV Series)](#51-dual-catalog-engine-movies--tv-series)
   - [5.2 OTT Watch Providers & Platform Discovery](#52-ott-watch-providers--platform-discovery)
   - [5.3 In-App Torrent Streaming & Verified HTTP Server](#53-in-app-torrent-streaming--verified-http-server)
   - [5.4 High-Performance Network Storage (SMB & NFS)](#54-high-performance-network-storage-smb--nfs)
   - [5.5 Storage Management & Removable Media](#55-storage-management--removable-media)
   - [5.6 Digital Audio Engine & AC3 Surround Transcoding](#56-digital-audio-engine--ac3-surround-transcoding)
   - [5.7 Video Playback & Google Cast Ecosystem](#57-video-playback--google-cast-ecosystem)
   - [5.8 Canonical Watch History & Cross-Source Resume](#58-canonical-watch-history--cross-source-resume)
   - [5.9 Cloud Library, FCM & Google Identity](#59-cloud-library-fcm--google-identity)
   - [5.10 Hardware Keystore & Security Model](#510-hardware-keystore--security-model)
   - [5.11 R8, ProGuard & App Shrinking Architecture](#511-r8-proguard--app-shrinking-architecture)
   - [5.12 Voice Manager & Asynchronous Text-To-Speech (TTS) Engine](#512-voice-manager--asynchronous-text-to-speech-tts-engine)
6. [Complete Suite of Sequence & Flow Diagrams](#6-complete-suite-of-sequence--flow-diagrams)

---

## 1. System Architecture Overview

La Torrentola is engineered following **Android Clean Architecture** principles paired with a reactive **MVI/MVVM (Model-View-Intent / Model-View-ViewModel)** unidirectional data flow. The application runs as a **Single-Activity App** powered by Jetpack Compose and AndroidX Navigation 3.

```mermaid
graph TD
    subgraph UI_Layer ["UI Layer - Jetpack Compose & TV Material 3"]
        MA["MainActivity"]
        NV["AppNavigation - Navigation 3"]
        LS["LoginScreen"]
        HS["HomeScreen"]
        DS["MovieDetailScreen"]
        SS["SearchScreen"]
        STS["SettingsScreen"]
        TVGR["TvGenreResultsScreen"]
        TVDS["TvDetailScreen"]
        TVES["TvEpisodeDetailScreen"]
        TDS["TorrentDownloadsScreen"]
        EMBS["ExternalMediaBrowserScreen"]
        OPS["OttProvidersScreen"]
        OCS["OttCatalogScreen"]
        LPA["LocalPlayerActivity"]
    end

    subgraph Presentation_Layer ["Presentation Layer - ViewModels"]
        AVM["AuthViewModel"]
        HVM["HomeViewModel"]
        DVM["DetailViewModel"]
        SVM["SearchViewModel"]
        STVM["SettingsViewModel"]
        TVHVM["TvHomeViewModel"]
        TVGVM["TvGenreResultsViewModel"]
        TVDVM["TvDetailViewModel"]
        TVEVM["TvEpisodeDetailViewModel"]
        TDVM["TorrentDownloadsViewModel"]
        EMBVM["ExternalMediaBrowserViewModel"]
        OPVM["OttProvidersViewModel"]
        OCVM["OttCatalogViewModel"]
        TPVM["TvPlayerViewModel"]
    end

    subgraph Domain_Services ["Domain & Core Services Layer"]
        TDS_SVC["TorrentDownloadService - Foreground"]
        HTTP["VerifiedTorrentHttpServer - NanoHTTPD"]
        RSM["RemoteStorageManager"]
        SMB["SmbStorageClient - smbj 0.15.0"]
        NFS["NfsStorageClient - native libnfs JNI"]
        PREFETCH["SmbPrefetchInputStream - 16 MB Buffer Pool"]
        RMDS["RemoteMediaDataSource - Media3"]
        RMHTTP["RemoteMediaHttpServer - Cast Proxy"]
        AUD_SINK["Ac3TranscodingAudioSink - Surround DSP"]
        MMR["MediaMetadataResolver & Canonical IDs"]
        TSR["TorrentStorageResolver & USB Inspector"]
    end

    subgraph Data_Layer ["Data Layer - Repositories & Databases"]
        AREP["AuthRepository"]
        UREP["UserLibraryRepository - Firestore Sync"]
        REP["YtsRepository / YtsService"]
        TR["TmdbRepository / TmdbService"]
        ER["EztvRepository / EztvService"]
        TIOR["TorrentioRepository / Service"]
        TEPR["TvEpisodeReleasesRepository"]
        OMDBR["OmdbRepository / OmdbService"]
        PTR["PublicTrackersRepository"]
        OSR["OpenSubtitlesRepository / Store"]
        FCMR["FcmRepository / FcmService"]
        DB["AppDatabase - Room"]
        WDAO["WatchHistoryDao"]
        TDAO["TorrentDownloadDao"]
        TVGDAO["TvGenreDao"]
        GENDAO["GenreDao"]
        MLK["Google ML Kit Translator"]
        PM["PreferenceManager"]
        SMBCS["SmbCredentialStore - Keystore"]
    end

    subgraph External ["External Services, Devices & Storage"]
        YTS["YTS Movie Catalog API"]
        TMDB["TMDB Catalog & Watch Providers"]
        EZTV["EZTV Torrent API"]
        TIO["Torrentio Scraper API"]
        OMDB["OMDb Ratings API"]
        OSAPI["OpenSubtitles REST API"]
        FCMBE["Firebase Cloud Messaging"]
        FIREBASE["Firebase Auth & Firestore"]
        CAST["Google Cast CAF Receivers"]
        NAS["Home NAS / PC - SMBv2/v3 & NFSv3/v4"]
        USB_DEV["USB Storage / Removable Media"]
    end

    MA --> NV
    NV --> LS
    NV --> HS
    NV --> DS
    NV --> SS
    NV --> STS
    NV --> TDS
    NV --> EMBS
    NV --> OPS
    NV --> OCS
    NV --> TVGR
    NV --> TVDS
    NV --> TVES
    MA --> LPA

    LS --> AVM
    HS --> HVM
    HS --> TVHVM
    DS --> DVM
    SS --> SVM
    STS --> STVM
    TVGR --> TVGVM
    TVDS --> TVDVM
    TVES --> TVEVM
    TDS --> TDVM
    EMBS --> EMBVM
    OPS --> OPVM
    OCS --> OCVM
    LPA --> TPVM

    AVM --> AREP
    AREP --> FIREBASE

    HVM --> REP
    HVM --> UREP
    DVM --> REP
    DVM --> TR
    DVM --> OMDBR
    DVM --> MLK
    DVM --> UREP

    TVHVM --> TR
    TVGVM --> TR
    TVDVM --> TR
    TVEVM --> TEPR
    TEPR --> TIOR
    TEPR --> ER
    TEPR --> TR

    OPS --> OPVM
    OPVM --> TR
    OCS --> OCVM
    OCVM --> TR

    STVM --> PM
    STVM --> FCMR
    STVM --> UREP
    STVM --> TSR

    TDVM --> TDAO
    TDVM --> TDS_SVC

    EMBVM --> RSM
    EMBVM --> SMBCS
    EMBVM --> TSR

    LPA --> TDS_SVC
    LPA --> HTTP
    LPA --> RSM
    LPA --> RMDS
    LPA --> RMHTTP
    LPA --> AUD_SINK
    LPA --> MMR
    LPA --> WDAO
    LPA --> UREP
    LPA --> OSR
    LPA --> CAST

    RSM --> SMB
    RSM --> NFS
    SMB --> PREFETCH
    SMB --> NAS
    NFS --> NAS
    RMHTTP --> CAST
    TSR --> USB_DEV

    REP --> YTS
    TR --> TMDB
    ER --> EZTV
    TIOR --> TIO
    OMDBR --> OMDB
    OSR --> OSAPI
    FCMR --> FCMBE
    UREP --> FIREBASE
    TDS_SVC --> PTR
    TDS_SVC --> HTTP
    TDS_SVC --> TDAO
    DB --> WDAO
    DB --> TDAO
    DB --> TVGDAO
    DB --> GENDAO
```

---

## 2. Tech Stack & Toolchain

* **Language**: [Kotlin 2.5+](https://kotlinlang.org/) utilizing the Kotlin K2 compiler with strong skipping mode enabled for Jetpack Compose.
* **Target SDKs**: `minSdk = 29` (Android 10, required for high-performance JNI, scoped storage, and libtorrent4j), `targetSdk = 37`, `compileSdk = 37.1` (Android 17 Cinnamon Bun minor API 1, required by Jetpack Compose BOM `2026.12.00`).
* **UI Framework**:
  * **Handheld / Foldables / Tablets**: Jetpack Compose BOM `2026.12.00` with pure Material 3 1.5 (`androidx.compose.material3`, zero Material 2 dependencies).
  * **Android TV & Google TV**: Jetpack Compose for TV (`androidx.tv.material3`, `androidx.tv.foundation`).
  * **Visual Polish**: [Haze 2.3](https://github.com/chrisbanes/haze) (`haze` + `haze-glass` + `haze-glass-material3`) hardware-accelerated Clear Liquid Glass (`GlassStyle.clear`) on individual handheld ExoPlayer controls and `RenderEffect` backdrop blur behind modal bottom sheets on Android 12+ (API 31+), paired with clean Material 3 Top App Bars and strict Android TV GPU sandboxing.
* **Dependency Injection**: [Hilt 2.61](https://developer.android.com/training/dependency-injection/hilt-android) with `@HiltViewModel` lifecycle scoping and `kotlin-metadata-jvm` aligned to `version.ref = "kotlin"` across `:app` configurations so `hiltJavaCompile*` matches the active Kotlin compiler metadata version.
* **Navigation**: [AndroidX Navigation 3](https://developer.android.com/jetpack/androidx/releases/navigation) Compose-first backstack with polymorphic `@Serializable` `Route` contracts.
* **Media & Audio Subsystem**:
  * [Media3 ExoPlayer 1.11.2](https://developer.android.com/media/media3/exoplayer) with custom `LoadControl`, `RenderersFactory`, and `RemoteMediaDataSource`.
  * Software Audio Fallback via [Media3 FFmpeg Decoder](https://developer.android.com/media/media3/exoplayer/customizing-playback#ffmpeg-extension).
  * [Google Cast SDK CAF](https://developers.google.com/cast) integration via `CastContext`, `SessionManager`, and `RemoteMediaClient`.
  * Custom real-time surround transcoding audio sink (`Ac3TranscodingAudioSink`).
* **P2P Torrent Engine**: [libtorrent4j](https://github.com/aldenml/libtorrent4j) (native C++ libtorrent 1.2+ bindings via JNI) with custom piece tracker (`VerifiedPieceTracker`), piece planner (`StreamingPiecePlanner`), and HTTP byte-range server (`VerifiedTorrentHttpServer`).
* **Remote Network Storage**:
  * **SMB**: [smbj 0.15.0](https://github.com/hierynomus/smbj) with persistent session pooling and asynchronous chunk prefetching (`SmbPrefetchInputStream`).
  * **NFS**: Native C [libnfs](https://github.com/sahlberg/libnfs) JNI bindings (`libnfs_jni.c` / `LibNfsNative.kt`) supporting NFSv3 and NFSv4, with an unmodified `libnfs` submodule and a hardened JNI broadcast UDP discovery loop (`jni_find_local_servers_safe` in `libnfs_jni.c`) that prevents `rpc->pdu` double-frees on `rpc_destroy_context`, pre-sizes `waitpdu` hash buckets (`rpc_set_hash_size(rpc, 64)`), clamps `poll()` deadlines, and serializes discovery calls via `NetworkStorageScanner.scanMutex` and `LibNfsNative.discoveryLock`.
* **Networking & Web APIs**:
  * [Retrofit 3.0](https://square.github.io/retrofit/) with [OkHttp 5](https://square.github.io/okhttp/) and Kotlin Coroutines `Flow`.
  * **Compression & Transport Optimization**: Integrated `okhttp-brotli` (`BrotliInterceptor`) negotiating `Accept-Encoding: br, gzip` across all Retrofit services and OpenSubtitles client. Delivers 15–25% smaller JSON payloads on Brotli-capable CDNs (Cloudflare on TMDB, Torrentio, OpenSubtitles, GitHub) with automatic, transparent fallback to `gzip`.
  * **HTTP Disk Cache**: Dedicated 30 MB on-disk `okhttp3.Cache` resolving `Cache-Control` and HTTP `304 Not Modified` headers for instant UI lookups and zero-byte revalidations.
  * **Unified Socket & HTTP/2 Multiplexing & Fast YTS Failover**: Reuses base `OkHttpClient` (`okHttpClient.newBuilder()`) across YTS fallback interceptors (prepended at index 0 to capture fallback logs, with tighter `5s` connect / `8s` read failover timeouts so dead mirrors roll over quickly) and Coil 3 `ImageLoader` (`OkHttpNetworkFetcherFactory`), sharing connection pools, TLS sessions, and HTTP/2 multiplexing while isolating image disk storage to Coil's dedicated disk cache (`.cache(null)`).
  * **Speculative Home Prefetch & In-Flight Request Coalescing (`YtsRepository`)**: Maintains a 3-minute in-memory page cache paired with single-flight `CompletableDeferred` coalescing. `LoginScreen` triggers `YtsRepository.prefetchHomeFirstPage(...)` on a singleton application-scoped `prefetchScope` (surviving `Route.Login` pop), allowing `HomeViewModel` to coalesce onto the in-flight request or consume the warm cache immediately and emit Page 1 progressively (`HomeUiState.Success`) before topping up subsequent pages.
  * [NanoHTTPD](https://github.com/NanoHttpd/nanohttpd) embedded micro-servers for loopback byte-range delivery and Cast LAN streaming.
* **Cloud & Persistence**:
  * [Room 2.8.5](https://developer.android.com/training/data-storage/room) as the fast, reactive Single Source of Truth for local state.
  * [Firebase Auth](https://firebase.google.com/docs/auth) with Google Credential Manager API.
  * [Cloud Firestore](https://firebase.google.com/docs/firestore) for multi-device cloud synchronization.
  * [Firebase Cloud Messaging](https://firebase.google.com/docs/cloud-messaging) for release notifications and deep linking.
* **On-Device AI**: [Google ML Kit Translate](https://developers.google.com/ml-kit/language/translation) for offline, zero-data summary translation.
* **Security**: Android Hardware Keystore (`AndroidKeyStore`) with AES-GCM 256-bit envelope encryption for network and third-party credentials.

---

## 3. Setup, Build & Testing Guidelines

### 3.1 Environment Prerequisites & Secret Injection
API keys and secrets MUST NEVER be hardcoded into version control. They are injected at build time via `local.properties`:

```properties
# Root local.properties
FIREBASE_WEB_CLIENT_ID=your_firebase_web_client_id.apps.googleusercontent.com
TMDB_API_KEY=your_tmdb_api_key_v3
OPEN_SUBTITLES_API_KEY=your_opensubtitles_api_key
```

* **Google Services Configuration**: Place the generated `google-services.json` inside the `app/` folder. Ensure the SHA-1 and SHA-256 fingerprint hashes match your local keystore.
* **Java Toolchain**: Java 17+ (Android Studio JetBrains Runtime / OpenJDK 17). Toolchain auto-detection can be configured via `gradle.properties`:
  ```properties
  org.gradle.java.installations.auto-detect=false
  ```

### 3.2 CLI Commands

#### Windows (PowerShell Core `pwsh` or Windows PowerShell):
```powershell
# Compile debug APK
pwsh -Command ".\gradlew.bat assembleDebug"

# Install on connected device/emulator
pwsh -Command ".\gradlew.bat installDebug"

# Run unit tests (Primary agent verification task)
pwsh -Command ".\gradlew.bat testDebugUnitTest"

# Generate JaCoCo code coverage report
pwsh -Command ".\gradlew.bat testDebugUnitTest jacocoTestReport"
```

#### Linux / macOS (POSIX Bash):
```bash
# Make wrapper executable
chmod +x ./gradlew

# Compile debug APK
./gradlew assembleDebug

# Run unit tests
./gradlew testDebugUnitTest
```

### 3.3 Git Submodules & Agent Skills Architecture
The repository uses Git Submodules to manage native external libraries and AI Agent Skills:
* **Native C/C++ Submodules**:
  * `app/src/main/cpp/libnfs`: High-performance userspace NFS client library.
  * `app/src/main/cpp/ffmpeg`: FFmpeg audio decoding pipeline.
* **Agent Skills Submodules ([Agent Skills Standard](https://agentskills.io/))**:
  * `.agents/skills` (`https://github.com/android/skills.git`): Official Android development skills (Compose TV, Navigation 3, Media3, Adaptive, Security, R8, LiteRT).
  * `.agents/firebase-skills` (`https://github.com/firebase/agent-skills.git`): Official Firebase agent skills (Auth, Firestore, Security Rules, Crashlytics, Analytics, Remote Config, AI Logic).
* **Cross-IDE Directory Junctions**:
  * Windows Junction: `.android-studio\skills` ➔ `.agents\skills`
  * Windows Junction: `.agents\skills\firebase` ➔ `.agents\firebase-skills\skills`
  * This structure exposes all skills recursively to both Android Studio (`.android-studio/skills`) and Agent frameworks (Antigravity, Cursor, Claude Code, Gemini CLI at `.agents/skills`).

### 3.4 Testing Architecture
* **Unit & Local Compose UI Tests (`app/src/test/`)**: Mirror the application package structure. Powered by **JUnit4**, **MockK**, **Turbine** (for Kotlin Flow state verification), **Google Truth**, and **Robolectric (`4.18.1`) + `androidx.ui.test.junit4`** in `testImplementation` (`testOptions.unitTests.includeAndroidResources = true` in `app/build.gradle`, configured with `app/src/test/resources/robolectric.properties` `sdk=35` / `@Config(sdk = [35])` because `compileSdk = 37` / `targetSdk = 37`). This runs real Jetpack Compose D-pad `onKeyEvent` / `performKeyInput` and stateful card/screen tests (`QualityChoiceDialogDpadTest`, `TorrentCardControlsStateTest`, `TorrentDownloadsScreenTest`) directly on the local JVM alongside pure unit tests (`TorrentCardActionHandlerTest`, `TorrentDownloadServiceTest`, `TorrentDownloadsViewModelTest`, `LocalPlayerActivityTest`, `TorrentCardStatusResolverTest`, `TorrentLaunchHelperTest`).
* **Zero APK Building Mandate for AI Agents**: In development and CI environments, running `testDebugUnitTest` is the mandatory verification step to confirm zero regressions across ViewModels, Repositories, Utility classes, and Compose UI components.

### 3.5 Build Variants & Package ID Co-existence (Debug vs Release)
* **Application Package Separation**:
  * **Release**: `com.martinrevert.latorrentola` (Launcher title: `La Torrentola`)
  * **Debug**: `com.martinrevert.latorrentola.debug` (Launcher title: `Debug`) via `applicationIdSuffix ".debug"` in `app/build.gradle`.
* **Co-existence**: Both Release and Debug variants can be installed and operated simultaneously on the exact same Android device without package conflicts.
* **Firebase & Google Services Configuration**: `app/google-services.json` contains entries for both `com.martinrevert.latorrentola` and `com.martinrevert.latorrentola.debug` so Google Auth and Firebase Messaging function seamlessly in both build types.
* **Variant-Specific Resources**: Debug icon label is customized via `app/src/debug/res/values/strings.xml` and `values-es/strings.xml` (`app_name = "Debug"`).

---

## 4. UI Architecture & Surface Design

### 4.1 Surface Branching (`Context.isTvDevice()`)
La Torrentola shares 100% of its ViewModels, Repositories, and Domain logic across all form factors. The presentation layer branches at the entry points:
* **Mobile / Tablet**: Uses `androidx.compose.material3` components inside `LaTorrentolaTheme`.
* **Android TV / Google TV**: Uses `androidx.tv.material3` components inside `TvLaTorrentolaTheme`.

### 4.2 Theme Mode Propagation & Dark Mode Trap Prevention
Compose `Dialog`s, `BottomSheet`s, and isolated windows spawn in distinct Android `Window` contexts that do not inherit ambient LocalProviders. Calling `TvLaTorrentolaTheme` without passing `themeMode` resets the theme to `THEME_SYSTEM`, breaking user Dark Mode on TV.

```kotlin
// Component-level contract
val effectiveThemeMode = remember(context, themeMode) {
    themeMode ?: PreferenceManager(context).getTheme()
}
if (context.isTvDevice()) {
    TvLaTorrentolaTheme(themeMode = effectiveThemeMode) { /* TV UI */ }
} else {
    LaTorrentolaTheme(themeMode = effectiveThemeMode) { /* Mobile UI */ }
}
```

### 4.3 Haze 2.3 Clear Liquid Glass (Material 3) & Sheet Backdrop Blur Architecture
* **Library Standard & Material 3 Bridge (`dev.chrisbanes.haze:2.3.0` + `ui/theme/HazeModifiers.kt`)**: Employs the stable Haze 2.3 modules (`haze`, `haze-glass`, and `haze-glass-material3`) across handheld surfaces via centralized helpers in `HazeModifiers.kt` (`rememberHandheldHazeState`, `hazeClearPlayerGlass`, `hazeSheetBackdropBlur`, `resolveClearPlayerGlassColors`), ensuring all glass surfaces remain formally bound to Material 3 theme tokens.
* **Transparent Edge-to-Edge Material 3 Top App Bars (Zero Haze, Zero Solid Scroll Fade)**: All `TopAppBar` instances across handheld and TV screens configure `TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)` with zero Haze blur, zero `hazeSource` plumbing, and no opaque scroll-fade background (`topBarAlpha`), preserving seamless edge-to-edge rendering as content scrolls beneath the top bar.
* **Per-Object Clear Liquid Glass on Handheld ExoPlayer (`hazeClearPlayerGlass`)**:
  * Applied individually to each circular action/transport button (`ControlButton` with `glassHazeState`), compact timestamp capsule, and Quick Seek / Double Tap pills in `LocalPlayerActivity` — never wrapping grouped slabs or bars so live video remains visible behind and between every control (especially on narrow portrait phones).
  * Composes `GlassStyle.clear` (shallow `2.dp` blur via `OpticalSizeValue.Fixed(2.dp)`) with `dev.chrisbanes.haze.glass.material3.material3(containerColor = ..., tint = ...)` backed by `MaterialTheme.colorScheme.scrim` (`14%` container / `12%` tint) and `MaterialTheme.colorScheme.outline` (`35%` `0.75.dp` rim border), with **no stacked opaque background**. Falls back on pre-Android 12 to translucent `scrim` fill (`42%`) + `1.dp` `outline` border.
  * Paired with an edge-only vertical gradient scrim (`0.38f -> Transparent -> Transparent -> 0.42f`) and soft dark text shadows on unboxed video titles.
* **Tier 2 — Full-Screen Backdrop Blur for Modal Bottom Sheets (`hazeSheetBackdropBlur`)**: Applied to `ActorDetailBottomSheet`, `GenreBottomSheet`, `TvGenreBottomSheet`, `CastBottomSheet`, `PlayerMobileBottomSheet`, and playback options sheets. Modal sheets render with opaque `MaterialTheme.colorScheme.surfaceContainerHigh`, while the parent screen root applies `Modifier.hazeSheetBackdropBlur(isSheetVisible, enabled = !isTv)` (`Animatable` 0.dp ↔ 18.dp over 250ms in `graphicsLayer` via `RenderEffect.createBlurEffect` on Android 12+), delivering smooth backdrop depth and WCAG AAA legibility without root recompositions.
* **ExoPlayer Media3 Live Video Sampling Pipeline & Android TV GPU Sandboxing**: On Handheld (`!isTv`), `PlayerSurface` configures `surfaceType = SURFACE_TYPE_TEXTURE_VIEW` with `Modifier.hazeSource(playerHazeState)` so per-object clear glass controls sample live video frames directly. On Android TV (`isTv`), `surfaceType = SURFACE_TYPE_SURFACE_VIEW` is preserved and all Haze/`RenderEffect` blurs are strictly bypassed (`rememberHandheldHazeState(true) == null`, `hazeSheetBackdropBlur(..., enabled = false)`).

### 4.4 Android TV Focus Trapping, High-Contrast Player Focus & D-Pad Scrubbing
* **Single Vertical Column Tree**: Eliminates focus search dead zones between sticky headers, chips, and grid items.
* **Dialog Focus Traps**: Dialogs use `androidx.compose.ui.window.Dialog(properties = DialogProperties(usePlatformDefaultWidth = false))` with opaque container surfaces ($\alpha \ge 0.95f$) to prevent D-pad events from leaking into underlying video surfaces.
* **Quality Selection Dialog D-Pad Routing (`QualityChoiceDialog` / `NextEpisodeTorrentDialog`)**:
  * **Non-Clickable Enclosures**: On Android TV, the dialog container uses non-clickable `androidx.tv.material3.Surface` (`SurfaceDefaults.colors`, zero `onClick` or `.clickable`), while the scrim `Box` and handheld `Surface` use `.pointerInput(Unit) { detectTapGestures { } }` instead of `.clickable(...)` so no outer wrapper steals or traps D-pad focus.
  * **Safe `LazyColumn` Focus Group & Restoration**: The quality list uses `rememberLazyListState()`, `Modifier.focusRequester(listFocusRequester).focusRestorer().focusGroup()`, and TV `contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)`. The pinned Close button routes `down` to `listFocusRequester` (never directly to an off-screen lazy item's `FocusRequester`), the initial TV focus `LaunchedEffect` returns early while `releaseToDelete != null`, and first-item attachment uses positional indices (`groupIndex == 0 && releaseIndex == 0`) rather than data-class equality.
  * **Fallback Chain, External Mode & Async Deletion Focus Recovery**: Initial TV focus resolves `firstItemFocusRequester -> listFocusRequester -> closeButtonFocusRequester`. When `onDownloadTorrent == null` in `TorrentHandlingMode.EXTERNAL_CLIENT`, each card wires `onDownloadClick = { onTorrentSelected(release) }` so every row exposes a focusable button. Tracking `hasDialogFocus`, `releaseToDelete`, and `downloadHashesKey` (`allDownloads`) restores focus inside the dialog if closing `DeleteTorrentDownloadsDialog` or an asynchronous Room deletion removes the focused `Delete` button.
* **YouTube Focus Isolation**: Embedded `YouTubePlayerView` instances are isolated (`descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS`) and overlaid with a focusable native `IconButton`.
* **High-Contrast Inverted TV Player Focus (`ControlButton`)**: On Android TV (`remember(context) { context.isTvDevice() }`), `PlayerControlsOverlay` wraps its dark-scrim overlay body in `TvLaTorrentolaTheme(themeMode = PreferenceManager.THEME_DARK)` (preserving user `themeMode` on modals/sheets) and uses `TvMaterialTheme.colorScheme` tokens exclusively. Player `ControlButton`s render via `androidx.tv.material3.IconButton` with `TvIconButtonDefaults.colors(containerColor = Color.Transparent, contentColor = resolvedTint, focusedContainerColor = TvMaterialTheme.colorScheme.onSurface, focusedContentColor = TvMaterialTheme.colorScheme.surface)` + `scale(focusedScale = 1.15f)` and explicit `buttonSize` framing, with `TvIcon` inheriting `LocalContentColor.current` so focused icons invert cleanly to high-contrast dark-on-light over the dark video scrim even when Light Mode is selected.
* **Predictable Time-Based D-Pad Timeline Scrubbing (`PlayerTvScrubHelper`)**: On Android TV, `WatchProgressSlider` computes `dur = duration.coerceAtLeast(0L)`, guards scrubbing on `dur > 0L`, intercepts `Key.DirectionLeft`, `Key.DirectionRight`, and `Key.DirectionCenter`/`Enter`/`NumPadEnter` (ignoring key-repeat `KeyDown` events on OK/Enter) via `onPreviewKeyEvent`, and delegates stepping to `PlayerTvScrubHelper` (`10s` for repeats `0..4`, `30s` for `5..12`, `60s` for `> 12`, proportionally scaled to `<= totalDurationMs` for short/sub-second clips, with finite-guarded `Double` precision in `fractionToPositionMs`). Scrub state resets and the `450ms` debounce `LaunchedEffect` cancels automatically on `(controller, currentMediaId)` transitions, committed seeks hold `currentPosition` briefly against the 250ms ticker until `onPositionDiscontinuity`/convergence/expiry, controls auto-hide normally 6 seconds after scrubbing finishes without being blocked by `isSliderFocused`, and all `onValueChange` / `onValueChangeFinished` callbacks (`PlayerControlsOverlay` and `RemoteCastCanvas`) guard on `isScrubbing && dur > 0L` to prevent accidental seeks to `00:00`.

### 4.5 Foldable & Constrained Viewport Adaptive Layout Architecture
* **Constrained Viewport Adaptability (< 360dp)**: To support compact vertical front/cover screens on foldables (e.g. Galaxy Z Fold, Pixel Fold with ~320dp–340dp viewport width and 21:9–23:9 aspect ratio) without data or functional loss:
  * **FlowRow & Adaptive Stacking for Dynamic Badges & Action Groups**: Metadata chips (year, runtime, resolution, language, genre, studio, director, certifications) and action button toolbars in `MovieDetailScreen`, `TvDetailScreen`, and `PlaybackErrorDialog` leverage `FlowRow` with item-level `softWrap = false` and `maxLines = 1`. In `DeleteTorrentDownloadsDialog`, the 3-action favorite variant uses a stacked `Column`, and the 2-action mobile variant stacks into a `Column` on constrained viewports (`< 360dp`) or uses equal-weight `Row` buttons on standard widths, inside a vertically scrollable body to prevent horizontal or vertical clipping.
  * **Decoupled Action Bars on Handheld Hero Layouts**: On mobile screen viewports (< 600dp), action buttons ("Ver Trailer", "Añadir a favoritos", "Compartir") are decoupled from the column beside the poster and positioned full-width beneath the poster row. This ensures buttons have sufficient horizontal breathing room.
  * **Adaptive Padding & Scaled Surfaces**: Layout margins (`12.dp` vs `16.dp`–`24.dp`) and poster widths (`100.dp` vs `115.dp`–`180.dp`) scale dynamically based on `LocalConfiguration.current.screenWidthDp < 360`. Dialog containers avoid rigid minimum widths (`widthIn(min = 320.dp)` removed) and use adaptive padding to prevent off-screen clipping.
  * **Shimmer Release Card Responsiveness & Unified Status/Control Surface**: `LiquidShimmerProgressCard` and `TorrentDownloadsScreen` share a single source of truth via `TorrentCardControls.kt` (`TorrentCardStatusResolver`, `TorrentStatusRows`, `TorrentActionButtonsRow`) and `CastRouteState.kt` (`rememberCastRouteState()`, hoisted once per screen/dialog and gated on Android 17 `ACCESS_LOCAL_NETWORK`).
    * Release badges wrap via `FlowRow` while dual **Player** and **Torrent** status rows render on shimmer cards only when local state exists (`download != null || isBufferActive || isCurrentPlayerItem`) and always in `TorrentDownloadsScreen`.
    * Outer card containers (`TvSurface` on TV, `Card` on Handheld) are non-clickable when explicit action buttons are displayed (Option A), routing touch and Android TV D-pad focus straight to the first visible circular icon-only action button (`focusRequester` + `focusUpTarget`). On Android TV only, passive child-focus tracking via a `remember`-stabilized `Modifier.onFocusChanged(tvFocusState.onFocusStateChanged)` followed immediately by `Modifier.focusGroup()` (`TvCardChildFocusResolver` + `rememberTvCardChildFocus`, guarding preview `initialFocused` against synthetic attach overrides) animates a tonal lift to `surfaceContainerHighest`, a draw-phase `graphicsLayer` micro-scale (`1.015f`, `150ms`), `zIndex(1f)`, and a subtle `1.5.dp` `onSurface` border (`0.45f` alpha) when not already highlighted by an active `primary` border, while `BringIntoViewModifierNode` (`bringFullCardIntoViewOnChildRequest()`) intercepts descendant `bringIntoView` requests so the full card stays visible inside TV lists whose `LazyColumn` uses `contentPadding` (`48.dp`/`12.dp` in `TorrentDownloadsScreen`, `8.dp`/`6.dp` in `NextEpisodeTorrentDialog`) to prevent scaled-edge clipping.
    * Actions separate playback from background transfer via `TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER`: **Torrent** (`CloudDownload` / `FileDownloadOff`, hidden at 100%) calls `TorrentCardActionHandler.performTorrentDownloadAction` with `autoOpenPlayer = false`; **Video Player** (`SmartDisplay` / `PauseCircle` / `CastConnected` / `Tv`) calls `performVideoPlayAction` with `autoOpenPlayer = true`; **Delete** (`Delete`, shown for partial and completed local torrents) always confirms via `DeleteTorrentDownloadsDialog` (propagating `themeMode`). `MovieDetailScreen.TorrentItem` (`MovieTorrentShimmerCard`) delegates to `TorrentCardActionHandler.performVideoPlayAction` / `performTorrentDownloadAction` and wires `onDeleteClick` across all mobile, wide, TV, and `MovieDetailContent` (`themeMode: Int? = null`) callers, while `TorrentCardStatusResolver` classifies `STATE_READY` with `0` seeds, `0` peers, and `0` speed as `STALLED` while keeping `STATE_COMPLETED` / `>= 100%` as `COMPLETED`.

### 4.6 YouTube-Style Portrait Player Controls (`PlayerControlsOverlay`)
* **Problem**: `PlayerSurface` is letterboxed with `resizeWithContentScale(ContentScale.Fit, videoSizeDp)` in the vertical center of a tall portrait screen. Pinning the overlay to `fillMaxSize()` placed the top bar under the status bar and the scrubber over the navigation bar (~250dp away from the picture), and six fixed icon buttons sharing a `Row` with `mediaTitle` (`weight(1f)`) squeezed the title to 0dp.
* **Portrait detection**: `isPortrait = !isTv && LocalConfiguration.current.orientation == ORIENTATION_PORTRAIT`. Android TV and landscape keep the original full-screen single-row layout, D-pad `FocusRequester`s and `onPreviewKeyEvent` handling untouched.
* **Video-anchored controls frame**: The overlay root is a `BoxWithConstraints`; in portrait the `AnimatedVisibility` container is `align(Center).fillMaxWidth().height(frame)`, where `frame = PlayerPortraitLayout.controlsFrameHeightDp(maxWidth, maxHeight, aspectRatio)` = video height (from `presentationState.videoSizeDp`, default 16:9), expanded to at least `max(width / (16/9), 200dp)` for CinemaScope movies, clamped to the container. Tap / double-tap gestures stay on the full-screen root, so tapping the black bars still toggles/seeks.
* **Layout inside the frame**: whisper-light edge-only vertical gradient scrim (`0.38f -> Transparent -> Transparent -> 0.42f`); top bar = individual clear-glass circular Back (`38.dp`) + unboxed `mediaTitle` (`titleSmall` with soft shadow, `maxLines = 2`, `weight(1f)`) + individual `36.dp` circular Subtitles, Cast, and More (`MoreVert`) buttons; center = 3 independent circular clear-glass transport buttons (rewind `44.dp`, play/pause `56.dp`, forward `44.dp`); bottom = compact clear-glass timestamp capsule + individual circular Fullscreen button (`36.dp`) and unboxed `WatchProgressSlider` directly on the video's bottom edge.
* **Overflow sheet (feature parity)**: `MoreVert` opens a `ModalBottomSheet` (`PlayerMoreOptionRow`) with Audio tracks, Search OpenSubtitles, Subtitle appearance and Stats for nerds (checked when active) — the exact callbacks used by the landscape/TV buttons.
* **Fullscreen toggle (handheld only)**: sets `requestedOrientation` via `PlayerPortraitLayout.targetOrientationForFullscreenToggle` (`SENSOR_LANDSCAPE` ↔ `PORTRAIT`). An `OrientationEventListener` calls `shouldReleaseOrientationLock` and restores `SCREEN_ORIENTATION_UNSPECIFIED` once the physical orientation matches the forced one and system auto-rotate is enabled. The manifest's `configChanges="orientation|screenSize|..."` keeps the activity and playback alive during rotation.
* **Immersive system bars & cutout protection (`Option A`)**: `WindowInsetsControllerCompat` with `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` hides status and navigation bars in handheld landscape at all times, and in portrait whenever `controlsVisible == false` (`PlayerPortraitLayout.shouldShowSystemBars`), restoring them on dispose. In handheld landscape (`!isTv && !isPortrait`), the controls box applies `Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))` before `padding(24.dp)`, and `onCreate` enables `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` plus `FLAG_KEEP_SCREEN_ON`, preventing 3-button navigation bars or camera cutouts from overlapping the Cast button, fullscreen exit button, or scrubber.

---

## 5. Core Subsystems

### 5.1 Dual-Catalog Engine (Movies & TV Series)
* **Movie Pipeline**: `MovieCatalogRepository` uses TMDB for movie search and for a Home feed that interleaves popular titles and current releases; the final deduplicated Home candidates from both sources are limited to valid release dates within the inclusive rolling two-year window through today, so neither source can reintroduce older titles. TMDB catalog and detail calls retain the active device language for titles and metadata, then use a parallel `en-US` response only to replace poster paths; actor combined-credit posters use the same language split and are matched by media type plus ID. English poster paths for TMDB-backed Favorites are refreshed through lightweight poster-metadata calls with bounded concurrency and an in-memory cache. If the English response has no poster path, the localized poster is not substituted. This is a best-effort selection based on TMDB's English-language response, not an `images?include_image_language` guarantee. Discovery lists require at least one usable YTS or Torrentio release with a recognized WEB/WEBRip/Blu-ray source; TS, CAM/CAMRip, and source-unclassified releases do not count toward availability or appear in movie torrent lists. Explicit TMDB search results remain visible even without a verified release so users can search for a title directly; opening its details still shows only qualifying torrents. Personal Favorites, Downloads, and Watch History remain intact and are not filtered by current release availability. Catalog availability requires a canonical IMDb ID; provider failures are treated as unknown availability rather than a confirmed absence. Detail screens load directly by TMDB ID and aggregate qualifying YTS and Torrentio releases, so a TMDB movie does not need a YTS catalog record to open. Movie genres come from the TMDB detail response and render as localized chips beneath the logo in handheld and TV layouts. Existing watch history remains keyed by its canonical IMDb `mediaId`; catalog changes do not alter Room entities, Firestore paths, or history keys. Detail requests enrich movies with TMDB cast/crew credits, OMDb aggregated ratings (Rotten Tomatoes, Metacritic, IMDb), and on-device ML Kit summary translation.
* **Favorites Badge**: `HomeViewModel.favoritesCount` combines movie and TV favorites without a 99-item cap. The Home toolbar renders the badge in its own dynamically sized action area, centers the exact count, and expands the badge width as the count gains digits.
* **TV Series Pipeline**: Powered by TMDB via `TmdbRepository` for series overview, seasons, and episodes. Series and season-summary poster paths come from the English-language response while localized titles, overviews, season labels, and episode data come from the active device language. Episode torrent releases are resolved via `TvEpisodeReleasesRepository`, which queries both `TorrentioRepository` and `EztvRepository` (matching by numeric IMDb ID with `tt` stripped).
* **Cinematic Immersive Layouts & TMDB Logo Resolution**: Both Handheld (`HandheldTvSeriesImmersiveContainer`) and Android TV (`TvSeriesImmersiveContainer`) utilize debounced D-pad/touch focus traversal (120ms) and dynamic transparent title logo resolution (`TmdbRepository.getTvSeriesLogo`) with cooperative coroutine cancellation and language-keyed memory caching.
* **10-Foot D-Pad Accessibility on Episode Details**: `TvEpisodeDetailScreen` establishes seamless bidirectional focus bridges between top navigation, the hero episode still banner (supporting `adaptiveLongClickable` for watch progress options), and categorized torrent release lists.
* **Next Episode Continuation Evaluation**: `SeriesContinuationState` evaluates whether a subsequent episode is ready to play, unaired, or if the series has concluded.

### 5.2 OTT Watch Providers & Platform Discovery
* `OttProvidersScreen` and `OttCatalogScreen` integrate with TMDB's `/watch/providers` endpoints.
* Enables browsing movies and TV series categorized by global streaming services (Netflix, Disney+, HBO Max, Amazon Prime Video, Apple TV+, etc.).
* Supports sorting by popularity, release date, and user ratings with seamless navigation directly to movie or TV detail screens.

### 5.3 In-App Torrent Streaming & Verified HTTP Server
The application features a high-throughput, hybrid sequential + rarest-first in-app streaming pipeline that eliminates the need for full pre-downloads while maximizing swarm bandwidth:
1. **`TorrentDownloadService` & `TorrentSessionConfig`**:
   * Manages a native `libtorrent4j` session restored from and saved to a warm persisted DHT/session state file (`libtorrent_session_state.dat`) for near-instant peer discovery across restarts.
   * Immediately invokes `TorrentSessionConfig.applyRuntimeOptimizations` after `manager.start(sessionParams)` to override `libtorrent4j`'s internal `alert.all_categories` reset with a Scudo-safe alert mask (`status_notification | piece_progress_notification | error_notification | storage_notification`), eliminating JNI alert floods from 16 KB block notifications while setting `aio_threads = 1` and `hashing_threads = 0` so piece hashing runs on the single disk worker (avoiding the non-atomic `EVP_MD` refcount race in `libtorrent4j 2.1.0-39` `arm64-v8a` OpenSSL `crypto/evp/evp_lib.c:858` that triggers `Scudo ERROR: invalid chunk state` `SIGABRT` crashes when `m_generic_threads` and `m_hash_threads` run concurrently).
   * Tunes `SettingsPack` for high-BDP Wi-Fi/broadband streaming: parallel multi-tracker announces (`announce_to_all_tiers = true`, `announce_to_all_trackers = true`), TCP preference in mixed-mode congestion control (`bandwidth_mixed_algo_t.prefer_tcp`), deep block request queues (`max_out_request_queue = 1500` on 64-bit, `500` on 32-bit), anti-head-of-line-blocking timeouts (`request_timeout = 6s`, `piece_timeout = 6s`, `prioritize_partial_pieces = true`), expanded 1 MB send buffer watermarks, and device-aware `max_queued_disk_bytes` (`8 MB` on 64-bit Android TV to absorb external USB/NTFS write stalls, `6 MB` on 32-bit ARM, `4 MB` on low-RAM devices via `ActivityManager.isLowRamDevice`, and `4 MB` on handheld).
2. **Dynamic 3-Tier Byte-Budgeted Streaming Piece Planner (`StreamingPiecePlanner`, `StreamingDownloadMode` & `TorrentStreamDiagnostics`)**:
   * Uses a **4-band byte-budgeted sliding priority gradient** (independent of piece size from 256 KB to 8 MB) that continuously slides forward every 2 seconds as `lastServedByteOffset` / `lastPlayheadByte` advances:
     * **Zone 0 — Emergency Head (`~16 MB`, clamped `2..6` unverified pieces)**: `Priority.TOP_PRIORITY` with speed-scaled realistic `setPieceDeadline` values (`calculatePieceDeadlineMs`) so slow links (e.g., 14 GB / 8 MB pieces at 1.9 MB/s) never expire all deadlines simultaneously and waste bandwidth on duplicate endgame blocks.
     * **Zone 1 — Near Lookahead (`+48 MB`, `4..32` pieces)**: `Priority.SIX` with **no** deadlines (parallel peer downloading without head-of-line blocking or duplicate-block waste).
     * **Zone 2 — Medium Horizon (`+128 MB`, `8..64` pieces)**: `Priority.FIVE` with **no** deadlines in `HYBRID_PROTECTED` / `FULL_RAREST_FIRST` (kept at `Priority.LOW` in `STRICT_SEQUENTIAL` so emergency buffering focuses 100% on the immediate head).
     * **Zone 3/4 — Far Ahead & Behind Playhead**: `Priority.LOW` in `STRICT_SEQUENTIAL` and `HYBRID_PROTECTED`, relaxing to `Priority.DEFAULT` in `FULL_RAREST_FIRST`.
   * Uses incremental edge `piecePriority` updates during linear playback (reserving full `prioritizePieces` batches for mode transitions and seeks), keeps `VerifiedTorrentHttpServer.onRangeRequested` 100% lock-free (zero `sessionLock`/JNI on the HTTP thread), creates `.nomedia` in torrent directories to curb MediaStore scanning, declares `android:installLocation="preferExternal"` in `AndroidManifest.xml` so fresh installs on Android TV devices with native `ext4` Adoptable Storage automatically land on the adopted volume (bypassing `/dev/fuse` portable USB bottlenecks, while transparently falling back to internal storage elsewhere), and caps 32-bit TVs to `45` connections / `6 MB` disk queue / `6s` request & piece timeouts.
   * Evaluates live contiguous verified runway ahead of the playhead against estimated playback bitrate (`estimateBitrateBytesPerSec`) and live download speed every 2 seconds via `StreamingPiecePlanner.evaluateDownloadMode`:
     * **`STRICT_SEQUENTIAL` -> `HYBRID_PROTECTED`**: Unsets `SEQUENTIAL_DOWNLOAD` (keeping `setSequentialRange(playhead, nearEnd)` + the 4-band gradient) once contiguous runway reaches `35 s × bitrate` (`48–160 MB`, `15%` cap on small files) with speed `>= 0.55×` bitrate, enabling balanced streaming even on tight ~1.9 MB/s links.
     * **`HYBRID_PROTECTED` -> `FULL_RAREST_FIRST`**: Relaxes far/behind pieces to `Priority.DEFAULT` once contiguous runway reaches `150 s × bitrate` (`192–384 MB`, `35%` cap) with `>= 1.6×` bitrate, or late-stage `>= 80%` verified with safe runway (`>= 18 s`), or contiguous verification reaches EOF.
     * **Zero-Cooldown Protective Re-Entry**: Immediately snaps back to `STRICT_SEQUENTIAL` (re-enabling `SEQUENTIAL_DOWNLOAD`) whenever contiguous runway drops below `18 s` (`24–80 MB`) or speed collapses below `0.45×` bitrate before reaching `hybridPromoteBytes`.
   * Emits structured 0.5 Hz `TorrentStreamDiag` telemetry (`TORRENT ...` from `TorrentDownloadService` and `PLAYER ...` from `LocalPlayerActivity`, including `mode`, `seq`, `speedKBps`, `contigMB`/`contigSec`, `near`/`med`, `gaps`, `wasteKB`, `exoBufMs`, `rebufCount`) for live calibration via `adb logcat -s TorrentStreamDiag:I`.
   * Uses a fast 1 MB initial container tail probe (`INITIAL_TAIL_PROBE_BYTES`) before launching the player to minimize Time-To-First-Frame (TTFF) on 4K remuxes, fetching any additional MKV `Cues` or MP4 `moov` index pieces on-demand when requested by ExoPlayer or Cast.
3. **`VerifiedPieceTracker`**: Listens to `PieceFinishedAlert` events (`piece_progress_notification`) and validates piece hashes in memory, querying `TorrentHandle.QUERY_PIECES` bitfields with bounds-safe `hasPiece(p)` checks to avoid native C++ IPC thread stalls.
4. **`VerifiedTorrentHttpServer` (Embedded NanoHTTPD)**:
   * Serves HTTP byte-range requests (`206 Partial Content`) only after every overlapping torrent piece passes its cryptographic SHA-1 hash check.
   * Unblocks socket reads as soon as `MIN_VERIFIED_READ_BYTES` (256 KB) is verified, opportunistically extending the verified read horizon up to `VERIFIED_CHUNK_BYTES` (1 MB) when pieces are already verified in memory, buffers disk reads in `READ_BUFFER_BYTES` (256 KB) chunks inside `VerifiedRangeInputStream` (~16× fewer disk `read()` syscalls than NanoHTTPD's 16 KB copy loop), and tracks the `RandomAccessFile` file pointer (`rafPosition`) to eliminate redundant `lseek64` syscalls during sequential streaming.
   * Tracks explicit shutdown state (`stopped: AtomicBoolean`) and exposes `isMediaFileAvailable()` so `TorrentDownloadService` gates stream readiness (`isReady`), `isReadyStreamAlive(infoHash)`, and server reuse (`openReadyPlayer`) on actual disk presence (`isFile && length > 0`), while in-flight requests during teardown/deletion abort immediately (`503 SERVICE_UNAVAILABLE` or `404 NOT_FOUND` via `AppLogger.w`) without fabricating synthetic Crashlytics non-fatal exceptions.
5. **Preemption, Race-Free Shutdown & Single-Owner Player Launch Coordination**:
   * **Synchronous Storage Check Before Preemption**: `TorrentLaunchHelper.validateLocalStorage` validates capacity and FAT32 limits synchronously before `TorrentCardActionHandler.preemptOtherTransfersAndPlayback` (shared with `TorrentDownloadsScreen.playItem`) and before `ACTION_DOWNLOAD`. Preemption stops/clears any non-matching `MediaController` item (even when `EXTRA_INFO_HASH` is blank), finishes background `LocalPlayerActivity`, dispatches `ACTION_STOP_STREAM` for non-matching `curInfoHash`, and pauses non-matching `activeBuffer` only when `state !in {STATE_PAUSED, STATE_COMPLETED, STATE_FAILED}`.
   * **Service Preemption & Shutdown Guards (`TorrentDownloadService`)**: `ACTION_DOWNLOAD` calls `preemptActiveTransfersAndPlayback` (invoking `clearOtherStreamEntries` and `removeAndStopStreamServer`) before early returns when `autoOpenPlayer == true`. `pendingAsyncCommands: AtomicInteger` + `canStopSelf()` + `stopSelfIfIdle` prevent premature `stopSelf` while ensuring idle shutdown after early-exiting async commands without leaking `openWhenReadyHashes`; `ACTION_PLAY_STREAM`/`openReadyPlayer` forward `imdbId` and `nextEpisodeInfo` into resurrected playback; `ACTION_PAUSE` / `updateDownloadState` never overwrite `STATE_COMPLETED` or `STATE_FAILED`; `downloadAndAwaitVerification` preserves `mediaTarget?.file?.absolutePath` on pause; and `processDownloadQueue` `finally` only clears `_activeBufferState` when its `infoHash` matches `request.infoHash`.
   * **Single-Owner `LocalPlayerActivity` Launch (`MainActivity` + `TorrentDownloadService`)**: `TorrentDownloadService.dispatchReadyStreamLaunch` writes to a consume-once `MutableStateFlow<Intent?>` (`pendingReadyStreamIntent` / `consumePendingReadyStreamIntent()`) when `MainActivity.isResumedForeground()` and `!LocalPlayerActivity.isPlayerActivityForeground()`, launching directly with `FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_SINGLE_TOP` otherwise (retaining `pendingReadyStreamIntent` in the background-service fallback to recover from Android 10+ BAL silent blocks). `MainActivity` collects `pendingReadyStreamIntent` under `repeatOnLifecycle(Lifecycle.State.RESUMED)` and launches `LocalPlayerActivity` once with `FLAG_ACTIVITY_SINGLE_TOP` (eliminating duplicate launches, `FLAG_ACTIVITY_REORDER_TO_FRONT` onto finishing instances, and background `controller.setMediaItem` races). `LocalPlayerActivity.onCreate`/`onNewIntent` clears `pendingReadyStreamIntent` idempotently.
   * **Exclusive InfoHash Active Matching & Cast/PiP Consistency**: `TorrentDownloadsScreen.isDownloadActiveInPlayer` matches `activeInfoHash` exclusively when non-blank (and rejects mismatched 40-char hex hashes in `activeMediaId` using non-hex lookarounds), excludes `Player.STATE_IDLE` / `STATE_ENDED` when `!isMediaPlaying` (matched across `TorrentCardActionHandler.resolveVisualState` and `launchReadyOrCompletedPlayback`), and attaches `onTimelineChanged` listeners alongside `MediaControllerHelper`. `LocalPlayerActivity.resolveIsNewMedia` prioritizes `EXTRA_INFO_HASH` / `extractInfoHash` over non-blank `mediaId` equality so switching between torrent releases (or distinct unresolved local files) always resets the controller, while `shouldUsePipFastPath` + `shouldAutoResumeExistingController` guard `EXTRA_FROM_PIP` against `STATE_IDLE`/`STATE_ENDED`/new media and resume paused TV/Cast playback. `TorrentDownloadsScreen` Mobile PiP switches serialize resume lookups with a cancellable `activePlayJob`, enrich `readyIntent` via value checks (`<= 0` / `isNullOrBlank`), resolve persisted `0` season/episode fallback (including Season 0 specials) via `resolveEffectiveEpisodeMetadata` + `TorrentDownloadsViewModel.getResumePositionMs`, and forward `EXTRA_NEXT_EPISODE_INFO` after validating `isReadyStreamAlive`.
   * **Partial-File Resume (`STATE_CHECKING`), Peer Recovery, Failure Reporting & Single-Tap Deletion**: While `libtorrent4j` hashes existing partial files on disk (`CHECKING_FILES` / `CHECKING_RESUME_DATA`), `TorrentDownloadService` reports `STATE_CHECKING` (with `TorrentPlayerStatusKind.CHECKING` and `TorrentTransferStatusKind.CHECKING` instead of false `STALLED`), gates `isReady`/completion/deadline updates, and locks Play/Download controls in `TorrentActionButtonsRow` (`isChecking = true`) while keeping Delete enabled. Upon exiting `CHECKING_FILES`, the service syncs the full `QUERY_PIECES` bitfield into `VerifiedPieceTracker`, re-applies file and startup priorities, unsets `AUTO_MANAGED`, resumes the handle, and forces `forceReannounce()` + `forceDHTAnnounce()` (plus a 15-second zero-peer reannounce fallback during buffering). Native `TorrentErrorAlert` and `status.errorCode()` errors are captured into `TorrentDownloadService.failureReasons` and surfaced in `TorrentStatusRows`. On `ACTION_DELETE`, `_deletingHashes` + `deletedActiveHashes` guard `updateDownloadRecord`/`updateDownloadState` against Room row resurrection and the Room row is deleted immediately before `sessionLock` teardown so single-tap deletion succeeds reliably even during disk hash checks.
6. **`PublicTrackersRepository`**: Dynamically fetches and caches live public tracker lists (`udp://`, `http://`, and `https://`) from GitHub (`ngosang/trackerslist`) to maximize peer discovery alongside DHT, PEX, and LSD.

### 5.4 High-Performance Network Storage (SMB & NFS)
Direct playback of high-bitrate 1080p and 4K media from local home servers without local file copying:
* **Session & Share Caching**: `SmbStorageClient` and `NfsStorageClient` maintain active session pools keyed by server credentials. Seeks and stream closes ONLY close the file handle, never the connection or tree-connect context.
* **Asynchronous Prefetch Engine (`SmbPrefetchInputStream`)**:
  * Solves SMB synchronous request/response decoder starvation.
  * Dedicated background worker thread continuously fetches 1 MB chunks ahead of the player cursor.
  * 16 MB ring buffer capacity with thread-safe `ByteBuffer` recycling pools to eliminate garbage collection pauses and dropped frames.
* **Direct Media3 Integration**: `RemoteMediaDataSource` registers custom `remote://` URIs directly into Media3's `DataSource.Factory`, bypassing loopback HTTP overhead for local playback.
* **Google Cast LAN Proxy (`RemoteMediaHttpServer`)**: Cast receivers cannot parse custom Android URI schemes. When casting remote files, `RemoteMediaHttpServer` serves the media over the LAN with full Private Network CORS headers (`Access-Control-Allow-Private-Network: true`).

### 5.5 Storage Management & Removable Media
* `StorageMountReceiver` listens to `ACTION_MEDIA_MOUNTED` and `ACTION_MEDIA_UNMOUNTED` broadcasts.
* `TorrentStorageResolver` and `StorageVolumeInspector` inspect internal and external storage volumes (USB drives, SD cards) and provide available space stats.
* `InsufficientStorageDialog` warns the user if available space is below torrent size thresholds.

### 5.6 Digital Audio Engine & AC3 Surround Transcoding
To ensure optimal audio fidelity and prevent silent stereo downmixes:
1. **Renderer Precedence**: `EXTENSION_RENDERER_MODE_ON` is strictly enforced (NEVER `EXTENSION_RENDERER_MODE_PREFER`). Direct hardware passthrough (`MediaCodecAudioRenderer`) takes precedence over software FFmpeg decoding.
2. **AC3 Surround Transcoding (`Ac3TranscodingAudioSink`)**:
   * Wraps Media3's `DefaultAudioSink`.
   * Real-time transcoding (AAC 5.1 -> AC3, E-AC3 -> AC3, DTS -> AC3) activates when the user enables the preference AND the connected soundbar/AVR does NOT support the source format natively, BUT DOES support AC3 bitstream passthrough (`SINK_FORMAT_SUPPORTED_DIRECTLY`).
3. **DTS-HD & DTS:X Bitstream Passthrough & Multichannel LPCM Decoding Preference (`decode_dts_hd_to_pcm`)**:
   * Internal Android TV audio HALs (MediaTek, Amlogic, Realtek) often cannot transmit IEC 61937 High Bit Rate (HBR) bursts (up to 24.5 Mbps) across the internal TV SoC bridge to HDMI eARC. Even when an eARC AVR advertises `ENCODING_DTS_HD` in EDID, opening `AudioTrack` with `ENCODING_DTS_HD` can lock the hardware playback clock (`getPlaybackHeadPosition() = 0`), freezing video rendering indefinitely while the buffer fills.
   * User-facing toggle `decode_dts_hd_to_pcm` is provided in Audio Settings, defaulting to `false` (disabled) so native bitstream passthrough is attempted first.
   * When enabled by the user: `Ac3TranscodingAudioSink.getFormatSupport` returns `SINK_FORMAT_UNSUPPORTED` and `MediaCodecAudioRenderer` returns `FORMAT_UNSUPPORTED_SUBTYPE` for `isDtsHdMime(...)` tracks. ExoPlayer automatically delegates DTS-HD to `FfmpegAudioRenderer` (`dca` decoder), decoding the lossless stream to pristine uncompressed multichannel LPCM (5.1/7.1) over eARC without hardware clock stalls, or transcoding to AC3 5.1 if the user enabled DTS-to-AC3. Standard DTS core (1.5 Mbps non-HBR) continues to pass through directly.
   * Proactive stall watchdog and error recovery: If DTS-HD passthrough is attempted with the setting disabled and playback freezes (watchdog detects position frozen at 0 while buffer is filled >= 2s for 4s, or `onPlayerError` receives an `AudioTrack` or decoder failure), `PlaybackErrorDialog` displays a specialized message recommending the user enable LPCM decoding, offering an actionable button to enable the preference and resume playback seamlessly.
4. **Tunneling & Audio Offload Prohibitions During Video Streaming**:
   * Video tunneling is explicitly DISABLED (`setTunnelingEnabled(false)`). When tunneling (`FLAG_HW_AV_SYNC`) is active during bitstream passthrough, Android TV audio HALs fail to emit hardware AV sync clock ticks, freezing video rendering. Software AV sync clock tracking (`AudioTrack.getPlaybackHeadPosition()`) is enforced for smooth playback.
   * Audio offload is explicitly DISABLED (`AUDIO_OFFLOAD_MODE_DISABLED`). Offload mode introduces multi-second buffer bloat and excessive startup preroll, causing noticeable delays on Dolby Atmos (E-AC3 JOC).
   * TV playback startup buffer (`TV_BUFFER_FOR_PLAYBACK_MS`) is optimized to 2,000 ms (2.0 s) for stable playback onset, with `TV_BUFFER_AFTER_REBUFFER_MS` set to 3,000 ms (3.0 s) to provide an ample safety cushion against stutter upon buffer underruns.
   * Forward network streaming buffer in `DefaultLoadControl` is sized per platform/ABI: 96 MB and up to 120 seconds (`prioritizeTimeOverSizeThresholds = true`, 10 s back-buffer) on 64-bit TVs, capped to 28 MB and 60 seconds with a 3 s back-buffer (`prioritizeTimeOverSizeThresholds = false`, paired with clearing Coil's in-memory bitmap cache in `LocalPlayerActivity.onCreate()` and `distinctUntilChanged()` completion observation in the player root) on 32-bit ARM TVs to prevent Java heap/ART GC frame drops during 4K playback, and 64 MB / 60 seconds (10 s back-buffer) on Mobile.
   * `DefaultAudioTrackBufferSizeProvider` caps passthrough buffer duration to 250 ms (`setPassthroughBufferDurationUs(250_000)`), preventing `AudioFlinger` memory allocation errors (`-12` ENOMEM) on 24.5 Mbps DTS-HD streams.
5. **Dolby Developer Standards & Theatrical Audio Attributes Alignment**:
   * **Dolby Official Developer Guidelines**:
     * Android TV: [Enabling Dolby Atmos and Dolby Audio in Android TV media apps](https://professionalsupport.dolby.com/s/article/Enabling-Dolby-Atmos-and-Dolby-Audio-in-Android-TV-media-apps?language=en_US)
     * Android Mobile: [Enabling Dolby Atmos in Android Mobile media apps](https://professionalsupport.dolby.com/s/article/Enabling-Dolby-Atmos-in-Android-Mobile-media-apps?language=en_US)
   * **Movie AudioAttributes (`USAGE_MEDIA` + `CONTENT_TYPE_MOVIE`)**: ExoPlayer in `PlaybackService.kt` sets `.setAudioAttributes(AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).setUsage(C.USAGE_MEDIA).build(), true)`. This engages Dolby Atmos theatrical DSP rendering and Android 13+ `Spatializer` on mobile devices, signals movie content to HDMI AVR/soundbar sinks, and coordinates automatic audio focus handling.
   * **Dolby Audio Format Taxonomy**:
     * `AudioFormat.ENCODING_AC3`: Dolby Digital
     * `AudioFormat.ENCODING_E_AC3`: Dolby Digital Plus
     * `AudioFormat.ENCODING_E_AC3_JOC`: Dolby Atmos via Dolby Digital Plus (Joint Object Coding)
     * `AudioFormat.ENCODING_AC4`: Dolby AC-4
     * `AudioFormat.ENCODING_DOLBY_TRUEHD`: Dolby TrueHD
   * In `DevicePlaybackCapabilities.kt`, streaming Atmos releases (E-AC-3 JOC) are properly checked against `ENCODING_E_AC3_JOC`, `ENCODING_E_AC3`, and `audio/eac3-joc` rather than demanding TrueHD hardware capabilities.

### 5.7 Video Playback & Google Cast Ecosystem
* **Single Player Architecture (`LocalPlayerActivity`)**: Orchestrates playback across ExoPlayer (local) and Google Cast (`CastPlayer`).
* **In-App Picture-in-Picture (`FloatingVideoPipOverlay`) & Single-Shot Surface Handoff**:
  * `FloatingVideoPipOverlay` renders a draggable mini-player using an `AndroidView` `TextureView` bound via `MediaController.setVideoTextureView(view)`. Because `MediaControllerImplBase` registers its own internal `SurfaceCallback` as the `TextureView.SurfaceTextureListener` (which only accepts one listener), `FloatingVideoPipOverlay` never overwrites `surfaceTextureListener` and instead listens to `LocalPlayerActivity.pipSurfaceHandoffTick` to re-bind the `TextureView` cleanly when returning from fullscreen.
  * When exiting `LocalPlayerActivity` (`finish()` / `onStop()`), `releaseVideoSurfaceForPipHandoff()` guarded by `hasClearedVideoSurfaceForExit` guarantees `mediaController?.clearVideoSurface()` is invoked at most once per exit transition, preventing delayed `onStop()`/`onDestroy()` lifecycle callbacks from sending unconditional `setVideoSurfaceWithSize(null, 0, 0)` IPCs that detach the PiP `TextureView`.
* **Partial Torrent Stream URI Integrity (`VerifiedTorrentHttpServer` vs. Sparse `file://`)**:
  * Partially downloaded torrents allocate sparse files on disk where only the initial startup buffer (`16–32 MB`) and tail cues (`1 MB`) are initially verified, while middle byte ranges contain zeroed (`0x00`) bytes until downloaded.
  * `PlayerIntentUtils.buildMediaItem`, `LocalPlayerActivity` (`handleIntent`, `buildPendingMediaItem`, `setupControllerMedia`, `refreshMediaItem`), `FloatingVideoPipOverlay`, and `TorrentCardActionHandler` strictly preserve the local loopback HTTP URI (`http://127.0.0.1:<port>/...`) and `EXTRA_PARTIAL_TORRENT_STREAM = true` whenever a torrent is not `STATE_COMPLETED`. This ensures forward seeks always route through `VerifiedTorrentHttpServer` (`onRangeRequested` + `awaitRangeVerified`) instead of reading unverified sparse zero bytes directly from `file://` (which would crash `MatroskaExtractor` / `VarintReader` with `IllegalStateException: No valid varint length mask found`).
* **Zero Speculative State Toggling**: Transport controls command explicit target states (`shouldPause ? pause() : play()`) to prevent race conditions.
* **Direct State Authority (`RemoteCastCanvas`)**: Listens to `RemoteMediaClient.Callback.onStatusUpdated()` as the single source of truth during Cast sessions, polling at 250 ms intervals for automatic self-healing.
* **Clean Cast Transition**: Device selection sheets dismiss immediately without artificial delays to eliminate UI flickering.
* **Android 17 (API 37) `ACCESS_LOCAL_NETWORK` & `MediaRouter2` (`Issue #581018323`) Discovery Gating**:
  * Apps targeting API 37 (`CINNAMON_BUN`) require the runtime `android.permission.ACCESS_LOCAL_NETWORK` permission (`AndroidManifest.xml`) to reach LAN Cast receivers (mDNS/SSDP/sockets) and SMB/NFS servers.
  * In Android 17, declaring `MediaTransferReceiver` activates `MediaRoute2Provider`. If `MediaRouter.addCallback` is registered before `ACCESS_LOCAL_NETWORK` is granted, `MediaRouter2ServiceImpl.onPermissionsChanged()` can fail to push routes after runtime grant without restarting discovery.
  * `LocalNetworkPermissionHelper` centralizes API 37+ checks, rationale vs. App Settings fallback resolution (`shouldOpenAppSettings`), active-scan `MediaRouter` callback flags (`resolveDiscoveryCallbackFlags`), and `CastMediaControlIntent` selector creation.
  * `CastBottomSheet` is the sole surface that registers `MediaRouter.addCallback` with `CALLBACK_FLAG_REQUEST_DISCOVERY` (and `CALLBACK_FLAG_PERFORM_ACTIVE_SCAN` during active scans), strictly gated behind `hasLocalNetworkPermission == true` and `isStarted` (`ON_START`..`ON_STOP`), refreshed on `Lifecycle.Event.ON_RESUME`. When permission is granted or a manual **Scan again** is triggered, `CastBottomSheet` unregisters active callbacks for 150 ms so `MediaRoute2Provider` resets global callback count to 0 before re-registering.
  * Passive selected-route observers (`CastRouteState` / `rememberCastRouteState()`, reused by `MovieDetailScreen`, `TvEpisodeDetailScreen`, `TorrentDownloadsScreen`, `LocalPlayerActivity`, and `FloatingVideoPipOverlay`) short-circuit immediately on Android TV (`isTvDevice() == true`) without touching `MediaRouter`, and on handheld use the zero-flag 2-arg `mediaRouter.addCallback(selector, callback)` overload gated on `LocalNetworkPermissionHelper.shouldRegisterPassiveRouteCallback(hasPermission, isStarted, isTv)` (`ON_START`..`ON_STOP`).
  * On Android TV (`isTvDevice() == true`), `PlaybackService` wires `exoPlayer` directly into `MediaSession` (bypassing `RemoteCastPlayer`, `CastPlayer`, and `CastContext`), and `LocalPlayerActivity` bypasses `safeGetCastContext`, `setupCastSessionListener`, and `MediaRouter` volume routing so the Cast sender `DynamiteModule` is never queried on TV.
  * `PlayerControlsOverlay` isolates timeline progress into `@Stable PlayerTimelineState` read exclusively by `PlayerControlsTimelineSection` and `PlayerQuickSeekProgressContent` (preventing outer overlay recompositions), syncs immediately on `onPositionDiscontinuity` / `onPlaybackStateChanged`, ticks at 1 Hz aligned to whole-second boundaries (`computeTimelineTickDelayMs`) only while `shouldPollControlsTimeline` is `true`, and idles at 0 Hz when controls are hidden or paused on completed local media.
  * `ExternalMediaBrowserScreen` exposes the same runtime prompt and App Settings fallback banner on the Network (SMB/NFS) tab for both Mobile and Android TV.
* **Media3 Stuck Buffering Detection, Bounded Load Error Retries & Stream Stall Resilience**:
  * **Bounded Load Error Policy (`PlayerStreamingConfig.buildLoadErrorHandlingPolicy`)**:
    * Overriding `DefaultLoadErrorHandlingPolicy.getRetryDelayMsFor()` unconditionally with a constant delay creates infinite retry loops on stalled torrent or network streams.
    * The bounded policy enforces `maxRetries = 6`. When `loadErrorInfo.errorCount > maxRetries`, it returns `C.TIME_UNSET` to terminate playback immediately. Furthermore, non-retryable errors (e.g. `ParserException`, `FileNotFoundException`, or cleartext denial) delegate to `super.getRetryDelayMsFor(loadErrorInfo)` returning `C.TIME_UNSET` rather than retrying.
    * For transient loopback connection delays within bounds, it returns `500L` for rapid socket recovery without exponential backoff lag.
  * **Bounded Stuck Buffering Detection (`PlaybackService.kt`)**:
    * `ExoPlayer.Builder.setStuckBufferingDetectionTimeoutMs(120_000)` configures `StuckPlayerDetector.StuckBufferingDetector` to flag stuck buffering within 2 minutes (120,000 ms), completely eliminating the default 10-minute (600,000 ms) unresponsiveness trap.
  * **Warning Logging & Actionable Recovery Dialog (`LocalPlayerActivity.kt` & `PlaybackErrorDialog.kt`)**:
    * In `onPlayerError`, stalls detected by `isStuckPlayerError(error)` and network connection drops are logged as warnings (`AppLogger.w`) rather than fatal errors (`AppLogger.e`), preventing normal network/torrent stalls from flooding Firebase Crashlytics with Non-fatal issues.
    * `LocalPlayerActivity` attempts a single automatic recovery before routing persistent stalls to `resolvePlaybackStallError(error)` (`isStallError = true`).
    * `PlaybackErrorDialog` displays a localized card (`R.string.player_error_stream_stalled_title` and `R.string.player_error_stream_stalled_message`) with an actionable **Retry** button (restarting local streaming and re-preparing the player) and a **Close** button, ensuring the player never silently freezes in `STATE_IDLE` on a black screen.
* **Proportional Multi-Layer Timeline Scrubber (`PlaybackBufferProgressCalculator` & `WatchProgressSlider`)**:
  * Visualizes five proportional layers across ExoPlayer (Handheld & Android TV) and Google Cast (`RemoteCastCanvas`, portrait & landscape): **Played** (`#E50914`), **Player Cache Buffer** (`#F2FFFFFF` on dark/video overlays, `onSurface @ 0.78f` on light Cast surfaces), **Contiguous Sequential Verified Torrent Ahead** (`#26C6DA` on dark/video, `#00838F` on light Cast surfaces — colorblind-safe against red), **Non-Contiguous Verified Torrent Pieces** (`#FFCA28` warm amber-gold on dark/video, `#D97706` deep amber on light Cast surfaces — highlighting rarest-first chunks and verified container tails anywhere on the timeline), and **Remaining** (`#47FFFFFF` on video overlays, `surfaceVariant` on Cast surfaces), with strict ordering `0f <= playedFraction <= playerBufferFraction <= torrentDownloadedFraction <= 1f`.
  * **Contiguous Piece Horizon & Verified Piece Spans (`VerifiedPieceTracker.contiguousVerifiedEndByte` & `verifiedByteRanges`)**: Walks verified piece bits via `BitSet.nextClearBit` from the active read byte inside the target file (respecting multi-file `fileOffset`), stopping at the first missing piece so scattered rarest-first pieces never inflate contiguous playable runway, while `verifiedByteRanges` scans `BitSet.nextSetBit`/`nextClearBit` in O(runs) to expose every verified byte span for the distinct amber-gold layer.
  * **Lock-Free Stream Byte Delivery Watermark (`VerifiedTorrentHttpServer` & `RemoteMediaHttpServer`)**: Tracks `lastServedByteOffset` via `AtomicLong` inside the streaming read loop (zero hot-path logging, safely clamped with `maxOf(0L, length)`). Both servers handle `Method.HEAD` without opening streams or mutating tracking state, ignore non-continuation tail/tiny probes (`StreamingPiecePlanner.calculateTailBytes`, `< 512 KB`), allow sequential continuations (`±256 KB` around the active watermark) to advance cleanly through the tail to `100%` EOF, and defer generation promotion until `>= 512 KB` (`MIN_STREAM_PROMOTION_BYTES`) is delivered on non-continuation streams so short open-ended probes cannot hijack active stream tracking. Exposed through `TorrentDownloadService.queryStreamProgressSnapshot`, `TorrentDownloadService.queryActiveServerProgress` (for completed Cast torrents), and `RemoteStorageManager.getActiveStreamProgress` (sequence-ordered, pruning dead servers, and stopping superseded instances).
  * **VBR-Safe Normalization & Cast Parity (`PlaybackBufferProgressCalculator`)**:
    * **ExoPlayer**: Anchors `playerBufferFraction` to exact `MediaController.bufferedPosition / durationMs`, then maps contiguous verified torrent bytes ahead of `lastServedByteOffset` (fallback `playerBufferFraction * fileLength`) onto `[playerBufferFraction .. 1f]` via `aheadBytes / remainingBytes`. Guarantees exact CBR equivalence, exact stall convergence (`aheadBytes == 0 => torrent == playerBuffer`), and `1.0f` EOF completion. Non-contiguous `verifiedByteRanges` map proportionally to `verifiedRanges` (`[0f..1f]`) while the torrent is in progress and clear automatically once completed or for non-torrent streams.
    * **Google Cast**: Because CAF `MediaStatus` omits `bufferedPosition` for progressive HTTP streams, `playerBufferFraction` combines `max(playedFraction, controllerBufferedFraction, lastServedByteOffset / fileLength)`, providing live Chromecast receiver cache visibility for both partial torrents and SMB/NFS NAS streams.
  * **Zero-Gap Multi-Layer Canvas Track (`WatchProgressSlider`)**: Replaces Material 3's default `SliderDefaults.Track` (whose `6.dp` thumb gap hides small player buffers on long movies) with a continuous rounded `Canvas` track (`8.dp`) that clips non-contiguous verified piece spans (`>= 1.5.dp` minimum visible width) to the pill track underneath the contiguous cyan runway, paired with a sleek M3E vertical pill thumb (`4.dp x 24.dp` resting, `6.dp x 28.dp` active) framed with a subtle contrast rim, passing `onDarkOverlay = true` in `PlayerControlsOverlay` and `onDarkOverlay = false` in `RemoteCastCanvas`.

### 5.8 Canonical Watch History, Cost-Optimized Sync & Completion Authority
To guarantee seamless watch history parity and minimal cloud consumption across Torrents, Local files, and Network Storage (SMB/NFS):
* **Canonical Movie IDs**: New watch-history writes use global industry-standard IMDb IDs (e.g. `"tt0111161"` for The Shawshank Redemption). Raw infoHashes, filenames, or legacy numeric IDs are strictly prohibited for new writes.
* **Canonical TV Episode IDs**: New writes use the IMDb composite format `"${imdbId}_s${season}_e${episode}"` (e.g. `"tt0944947_s1_e2"` for regular episodes, `"tt0944947_s0_e1"` for Season 0 specials). New records never use legacy `"media_..."`, `"tmdb_..."`, or `"tv_..."` keys.
  * **Season 0 Specials Canonical Integrity**: Season 0 episodes are parsed, resolved, and stored canonically as `${imdbId}_s0_e${episode}` instead of falling back to raw title strings.
  * **Season 0 Series Progress Exclusion**: Specials possess their own individual status chips in episode detail views, but are strictly excluded from series-level progress percentage calculations and completion state evaluations.
* **Canonical IMDb Identity & Zero Data Loss**: Room and Firestore writes and all TV progress reads use canonical IMDb keys (`tt...`). Titles and numeric catalog IDs are never identity fallbacks. Existing noncanonical stored rows are left untouched.
  * **Sentinel Key Defense**: Attempted persistence of invalid or empty keys (`"unknown_movie"`, `"unknown_episode"`, or blank) is strictly intercepted and dropped in `UserLibraryRepository.savePlaybackProgress`, preventing corrupted document creation in Room or Firestore.
* **Inverse Metadata Resolution (`MediaMetadataResolver`)**: Filenames from NAS or local storage are regex-cleaned and queried against TMDB/YTS asynchronously to resolve both numeric and IMDb IDs before saving watch history.
* **IMDb-Only Episode Progress Identity**:
  * Episode progress is indexed and associated with series only by the canonical IMDb identifier embedded in the episode key, independent of display titles and TMDB numeric identifiers.
  * Older Room favorites can have a blank `imdbId` because the schema migration added that column with an empty default. When canonical episode history exists, `SearchViewModel` resolves the favorite's IMDb identifier through TMDB using its saved TMDB series ID, then matches history only by IMDb. The corrected identifier may be cached in `tv_progress_cache`; the favorite record and watch-history rows are not rewritten. TMDB IDs are metadata lookup inputs, never progress identities.
  * When a series is resolved from a history episode's IMDb ID, that queried canonical IMDb remains authoritative if TMDB's returned summary omits or disagrees with its external ID. Titles are display metadata only; unresolved or mismatched IMDb IDs produce no inferred progress, and Room/Firestore history rows are never changed.
* **Upcoming Seasons & Availability Rules (`TvSeriesProgressCalculator`)**:
  * When a new season chip exists (e.g. Season 2) but has empty episode counts, has no available torrents, has not yet aired (`airDate > todayIso`), or has no air date announced yet (`airDate.isNullOrBlank()` for season > 1 when earlier seasons have aired), it is ignored in completion checks. If all previous available seasons are completed, the series status remains **"Watched"** until episodes of the new season air and become available.
  * Unreleased series with future air dates and 0 views remain **"Unwatched"**.
  * **Unified SSOT Progress Model**: `isSeriesWatched`, `isSeriesInProgress`, and `isSeriesUnwatched` derive directly from `TvSeriesProgressCalculator.calculateProgressPercent`. Completed series reach 100% without arbitrary caps and never appear in "Watching".
  * **Offline-First Room TV Progress Cache (`tv_progress_cache`) & Lightweight Bounded Enrichment**: Because Room's `FavoriteTvSeriesEntity` stores lightweight summaries without `seasons`, `AppDatabase` (v15) adds a standalone device-shared `tv_progress_cache` table (`TvProgressCacheEntity` / `TvProgressCacheDao`) completely decoupled from `favorites_tv` and Firestore sync, with adaptive TTL (**6 hours** for ongoing/in-production series, **7 days** for ended/canceled series). When opening Favorites or Watching TV, `SearchViewModel` skips TMDB enrichment for known-IMDb series with no matching episode history (and when watch history has no episodes), hydrates cached metadata from Room first, refreshes stale entries silently in the background, and fetches true cache misses concurrently (`Semaphore(6)` + `async`/`awaitAll`) via the lightweight `TmdbService.getTvProgressSummary` endpoint (`append_to_response="external_ids"`). Favorites missing IMDb metadata are resolved from their saved TMDB series ID and TMDB external-ID metadata; title matching is never used. While true misses are pending under progress-dependent filters (`IN_PROGRESS`, `WATCHED`, `UNWATCHED`), `_uiState.value` remains `SearchUiState.Loading` (`MovieListPlaceholder`), eliminating post-load poster shrinking. `HomeViewModel` also triggers a one-shot low-priority background pre-warm (`Semaphore(4)`) for favorited series with episode progress.
* **Favorites Filter Ordering & Watching Feeds Contract (`FavoritesFilter`)**:
  * **Favorites Filter Hierarchy**: The `FavoritesFilter` enum is strictly ordered to match user workflow priority: `IN_PROGRESS` (Watching), `UNWATCHED` (Unwatched), `WATCHED` (Watched), `ALL` (All), `MOVIES` (Movies), and `TV_SERIES` (TV Series).
  * **Default Filter**: `SearchViewModel` initializes `selectedFavoritesFilter` to `FavoritesFilter.IN_PROGRESS`, ensuring users instantly resume active media when opening their Favorites library.
  * **Home Watching Discovery Chips**: Both Movies and TV Series Home catalogs expose a dedicated "Watching" discovery chip. In Movies, `showWatchingMovies()` filters uncompleted movies in progress (`progressPercent in 1..94` and `!isCompleted`) sorted by most recent watch timestamp. Resolved movies are cached in-memory (`watchingMoviesCache`) to prevent redundant YTS lookups, and state resolution completion (`isComplete: Boolean`) guarantees a clean transition to `SearchUiState.Empty` if in-progress titles cannot be resolved. In TV Series, `showWatchingTvSeries()` evaluates regular episodes against `TvSeriesProgressCalculator.isSeriesInProgress(series, watchMap)`, short-circuiting immediately when `episodeProgress.isEmpty()`, preserving `SearchTvUiState.Loading` while asynchronous TMDB enrichment is in-flight (`hasPendingFetches`) to prevent empty-state flashes, and preserving canonical `imdbId` on external lookups.
* **Favorites UI Performance & Focus Decoupling (`FavoriteItemsGrid`)**:
  * In `SearchScreen` Favorites tab, item focus is decoupled (`onMovieFocus = null`, `onSeriesFocus = null`) to eliminate background network calls and banner recomposition when scrolling via TV remote D-pad.
  * In `FavoriteItemsGrid`, `uiState.favoriteSeries` is consumed directly without falling back to raw unfiltered lists. Watch progress maps (`seriesProgressPercentMap`) build a single `TvSeriesProgressIndex` across the collection via `TvSeriesProgressCalculator.buildEpisodeProgressIndex(watchHistoryMap.values)`, executing O(1) indexed lookups with zero regex re-parsing for silky smooth 60fps scrolling.
* **Single Source of Truth & Zero Ticker Firestore Writes**:
  * Local Room database (`WatchHistoryDao`) is the immediate single source of truth, updated on every 10-second ticker tick during active playback (`userLibraryRepository.savePlaybackProgress(progress, syncRemote = false)`).
  * Remote writes to Cloud Firestore (`users/{uid}/watch_history`) with `syncRemote = true` are strictly dispatched only on state transitions: pause, stop, player exit (`onPause`, `onStop`, `onDestroy`, `PlaybackService.onDestroy`), Cast session detachment, or completion (>95% threshold or manual toggle). This reduces Firestore writes by >99% and avoids read amplification loops.
* **Completion Authority Contracts**:
  * **External Client (`TorrentHandlingMode.EXTERNAL_CLIENT`)**: Because playback cannot be monitored externally, handing off a torrent to an external app immediately writes a 100% completed `PlaybackProgress` and persists a `DownloadedEpisode` or `DownloadedMovie` in Room and Firestore.
  * **Internal Playback (ExoPlayer & CastPlayer)**: Surpassing 95% of total media duration (`positionMs >= (durationMs * 0.95f).toLong()`) automatically registers the item as completed and writes the corresponding `DownloadedEpisode` or `DownloadedMovie`. Starting a stream buffer or playback in internal mode NEVER prematurely marks an episode or season as downloaded/completed.
  * **Season Consumption Badges (`TvDetailScreen`)**: Season completion badges evaluate the union of `seriesDownloads` and `watchHistoryMap` entries (`progress.isCompleted || progress.progressPercent >= 95`), correctly reporting completed vs. partial seasons on both Android TV and handheld devices without premature completion.
  * **TV Series Poster Overall Progress (`TvSeriesProgressCalculator`)**: Poster progress bars in catalog grids (Home, Favorites, Search) calculate the true overall consumption percentage across all episodes and seasons, avoiding false 100% displays caused by single-episode completion.
* **Next Episode Lifecycle & Hardware Decoder Cleanup**:
  * **Dialog Buffering Retention**: `showNextEpisodeDialog` remains open while the selected `TorrentReleaseShimmerCard` buffers up to 100% (`STATE_READY`). The dialog is only dismissed when `onNewIntent` receives the ready playback intent.
  * **Single-Back Exit, In-Dialog Delete Spinner & Storage Retry**: When playback reaches `STATE_ENDED`, `PlayerControlsOverlay` hides controls and disables its `BackHandler` (`shouldEnableControlsBackHandler(controlsVisible, isPlaybackEnded)`), preventing double-Back exits on TV D-pad. `DeleteTorrentDownloadsDialog` accepts `isDeleting` so deletion keeps the dialog open with a spinner (locking dismissal until cleanup finishes); pressing Back on `DeleteTorrentDownloadsDialog` or `NextEpisodeTorrentDialog` calls `exitPlayerAfterPlaybackEnded()` directly without opening downstream dialogs. If auto-play fails with `TorrentLaunchResult.InsufficientStorage`, `reopenNextEpisodeOnStorageDismiss` ensures dismissing `InsufficientStorageDialog` reopens `NextEpisodeTorrentDialog` so the user can choose a smaller release.
  * **Pinned Header Close Affordance**: `QualityChoiceDialog` pins a dedicated Close icon button in the header outside `LazyColumn` for effortless dismissal on both mobile and TV D-pad navigation.
  * **Hardware Decoder Release & Surface Rebind**: When switching episodes or receiving a new intent in `LocalPlayerActivity` (`singleTop`), previous media and video surfaces are cleared immediately (`stop()`, `clearMediaItems()`, `clearVideoSurface()`, `SubtitleServerRegistry.stopAll()`) and `surfaceRebindKey` is incremented at Activity scope, completely rebuilding `PlayerSurface` with a fresh `SurfaceView` and eliminating video stalls or black screens.
  * **Listener Management**: `Player.Listener` references on `MediaController` are held and detached prior to attaching new listeners or during `onDestroy()`, preventing duplicate callbacks.
* **Next Episode Multi-Stream Validation**:
  * Candidate streams from Torrentio are strictly validated via `TorrentioMetadataParser.matchesEpisode` and `isSeasonPack` to ensure multi-season packs and mismatched or previous episodes are excluded, guaranteeing that the next episode dialog always downloads the correct succeeding chapter.

### 5.9 Cloud Library, FCM & Google Identity (Room SSOT & Multi-Account Isolation)
* **Room as Single Source of Truth (SSOT)**:
  * In `AppDatabase` (v15), all user library state (favorites, downloads, watch history) lives in local Room tables (`favorites_movies`, `favorites_tv`, `downloaded_movies`, `downloaded_episodes`, `watch_history`), alongside the device-shared TMDB season schedule cache (`tv_progress_cache`).
  * The UI and ViewModels observe Room exclusively via reactive Kotlin Flows. Zero real-time `addSnapshotListener` listeners are attached during normal navigation, reducing recurring Firestore read billing by >99.5% and keeping cloud consumption securely inside the Google Cloud Free Tier (50,000 reads/day).
  * **Persistent Disk Cache**: Firestore SDK is initialized with `PersistentCacheSettings` instead of in-memory caching, retaining offline documents across process death and cold boots.
* **Multi-Account & Shared Device Profile Isolation**:
  * On shared devices (such as Android TV, Chromecast with Google TV, or shared family tablets), user data is isolated by `userId` (composite primary keys `[userId, id]` across all library tables).
  * The `saved_accounts` table records each authenticated Google account (`uid`, `displayName`, `email`, `photoUrl`, `lastActiveTimestamp`), enabling OTT-style avatar profile switching ("Who is watching?") without clearing local device databases on logout.
  * When a user logs out or switches accounts, Room preserves all accounts' local progress and favorites. Switching accounts instantly switches Room query scopes (`WHERE userId = :activeUid`) with zero network roundtrips.
* **Disney+ Profile Selector, Passwordless Biometric Unlock & Zero-Flicker Exit**:
  * On cold start, `AppNavigation.kt` always initializes at `Route.Login` so returning users are greeted by the OTT profile selector ("¿Quién anda ahí?") before entering `Route.Home`.
  * To prevent a momentary flash ("fogonazo") of `WelcomeLoginBody` while Room asynchronously loads `saved_accounts`, `AuthViewModel.savedAccounts` initializes with `null` (`StateFlow<List<SavedAccountEntity>?>`) and `AuthRepository.savedAccountsFlow` combines `savedAccountDao.observeAll()` with `_currentUserFlow`. `LoginScreenContent` renders only the themed background surface while `savedAccounts == null`, transitioning directly to `ProfileSelectorBody` once accounts emit.
  * **Zero-Flicker Exit Transition**: To prevent the profile selector from flashing when logging in with a new Google account or selecting an avatar, `LoginScreenContent` guards both `ProfileSelectorBody` and `WelcomeLoginBody` with `savedAccounts != null && authState !is AuthState.Success`, displaying only the clean themed background surface during exit transitions. `AppNavigation.kt` avoids premature auth state resets on login success, deferring `authViewModel.resetAuthState()` to `LoginScreen`'s `DisposableEffect(Unit) { onDispose { ... } }`.
  * On handheld devices, tapping any saved profile avatar invokes `BiometricAuthHelper.authenticate` (`androidx.biometric.BiometricPrompt` and `BiometricManager`) to unlock the profile via fingerprint, face, or device PIN/pattern passwordlessly. If the selected profile matches the active Firebase session, it proceeds immediately to `Route.Home` with a background delta sync; otherwise (or on biometric cancellation/fallback), it invokes Google Sign-In via Credential Manager.
  * On Android TV (`isTvDevice() == true`), avatars are navigated using standard D-pad spatial focus traversal, instantly activating the profile without biometric prompts.
* **Controlled Cloud Synchronization**:
  * **Bootstrap Sync**: When signing in on a new device, `syncFromCloud(forceFull = true)` performs a one-shot bootstrap and populates local Room tables. For every account without `watch_history_backfill_v1` metadata, it also imports the entire `watch_history` collection in timestamp-descending pages of 100 documents. The per-user marker is written only after every page succeeds; failures leave it absent so a later sync retries, without changing the Room schema or canonical IMDb document keys. This repairs histories that older limited reads permanently skipped.
  * **Full Library Delta Sync**: Background library synchronizations (`syncFromCloud`) query changes modified after `lastSyncTimestamp` (`whereGreaterThan("updatedAt", lastSync)`), throttled to at most once every 15 minutes (delegating to `syncWatchHistoryDelta` when throttled). Accounts still missing the one-time history backfill marker bypass this cooldown until the full paginated import succeeds.
  * **Near-Instant Watch History Delta Sync (`syncWatchHistoryDelta`)**: Dedicated single-field Firestore delta query (`whereGreaterThan("timestamp", lastSync - 5_000L).orderBy("timestamp", DESCENDING).limit(50)`, requiring zero composite indexes), serialized via `watchHistoryDeltaMutex` (with initial bootstrap delegated outside the mutex), tracked under `COLLECTION_KEY_WATCH_HISTORY_DELTA`, and throttled by a **30-second cooldown**. Automatically invoked on `MainActivity.onResume`, Favorites/Watching entry, and bypassed (`force = true`) on Home pull-to-refresh. Delivers ~0–30s cross-device progress convergence (e.g., Android TV → Phone) at minimal read cost while keeping the player's 10-second ticker strictly Room-only (`syncRemote = false`).
  * **Settings Sync**: Remote user settings (`settings/config`) are synchronized on login and saved on demand; individual ViewModels no longer attach duplicate real-time listeners.
* **Google Credential Manager**: Modern, one-tap identity retrieval via `GetGoogleIdOption` passing ID Tokens directly to Firebase Auth.
* **Push Notifications**: Managed by `MyFirebaseMessagingService`, `FirebaseMessagingInitializer`, and `FcmRepository`, registering tokens with the optional notification backend (`FcmSyncResult`: `Success`, `Skipped` when `FCM_BASE_URL` is blank, `TransientFailure` for I/O or HTTP `5xx`/`408`/`429`, and `PermanentFailure` for client `4xx` or unexpected runtime errors) and enabling deep-linking into specific movie or series destinations. `FirebaseMessagingInitializer` uses a `SupervisorJob() + Dispatchers.IO` scope, skips already-synced tokens, deduplicates concurrent in-flight syncs across `LaTorrentolaApp.onCreate()` and `MainActivity.onCreate()`, applies a 60-second monotonic cooldown on transient outages without counting retries, and pauses backend sync for the current session after 5 consecutive permanent rejections via `AppLogger.w` without reporting synthetic Crashlytics non-fatals or disabling the user's `pushEnabled` preference (preserving FCM topic delivery).

### 5.10 Hardware Keystore & Security Model
* Sensitive credentials (OpenSubtitles passwords, SMB network passwords) are never stored in plaintext.
* Encrypted using AES-256 GCM authenticated encryption via `OpenSubtitlesCredentialStore` and `SmbCredentialStore`, with keys permanently bound to the device's hardware-backed Secure Element or TrustZone (`AndroidKeyStore`).

### 5.11 R8, ProGuard & App Shrinking Architecture
* **No Blanket Wildcard Keeps**: Package-wide wildcard keeps (`-keep class com.martinrevert.latorrentola.** { *; }`) are strictly prohibited to permit dead-code stripping, member inlining, and identifier obfuscation.
* **Annotation-Driven Model Retention**:
  * `@SerializedName`: `-keepclassmembers class * { @com.google.gson.annotations.SerializedName <fields>; }`.
  * Firestore Documents: `-keepclassmembers @com.google.firebase.firestore.IgnoreExtraProperties class * { public <init>(); <fields>; <methods>; }`.
  * Kotlinx Serialization: `-keep,allowoptimization @kotlinx.serialization.Serializable class * { *; }`.
* **Reflection & JNI Entry Points**: Targeted constructor keeps for `AppCastOptionsProvider` and explicit JNI preservation for `libtorrent_jni` and `LibNfsNative`.

### 5.12 Crashlytics Error Reporting, Cancellation Suppression & Transient Network Dampening
* **Single Gateway**: Non-fatal reporting flows through `AppLogger.e` / `AppLogger.recordException` -> `CrashlyticsManager.logError` -> `recordException`.
* **Coroutine & Future Cancellation Suppression**: All `suspend` functions and coroutine `catch (e: Exception)` blocks rethrow `CancellationException` (`if (e is CancellationException) throw e`) to preserve structured concurrency. As a defense-in-depth gate, `CrashlyticsManager.findCancellationCause(throwable)` / `isCancellationError(throwable)` (delegated by `AppLogger.isCancellationError`) walks the cause chain (max depth 6) for `java.util.concurrent.CancellationException` (covering `kotlinx.coroutines.CancellationException`, `JobCancellationException`, and `ListenableFuture` cancellations) and ignores them at debug level without emitting Crashlytics breadcrumbs or non-fatal reports.
* **Transient Network Dampening**: `CrashlyticsManager.findTransientNetworkCause(throwable)` / `isTransientNetworkError(throwable)` (delegated by `AppLogger.isTransientNetworkError` with no cyclic dependency) walks the cause chain (max depth 6) and matches `UnknownHostException`, `ConnectException`, `NoRouteToHostException`, and `SocketTimeoutException`. These are device-side conditions (offline, DNS failure, captive portal, flaky Wi-Fi), so they are downgraded to `AppLogger.w` (logcat plus a Crashlytics breadcrumb) and are never recorded as non-fatal issues.
* **Final Gate**: `CrashlyticsManager.recordException` and `logError` apply both `findCancellationCause` and `findTransientNetworkCause` checks before reaching `FirebaseCrashlytics`, so any code path reaching Crashlytics directly (including OkHttp HTTP/2 `SocketTimeoutException: timeout` or cancelled jobs/futures) is filtered cleanly.
* **Graceful Degradation**: Repositories (`TorrentioRepository`, `EztvRepository`, `FcmRepository`, etc.) keep returning empty or typed transient results on these failures, so the UI and user notification preferences are unaffected. In particular, `FirebaseMessagingInitializer` never synthesizes null-throwable `AppLogger.e` exceptions when backend token sync retries are exhausted; transient I/O/5xx/408/429 outages and 4xx/retry-cap events are recorded solely as `AppLogger.w` warning breadcrumbs.
* **Obsolete Video Surface Recovery**: `MediaCodecVideoRenderer` failures caused by invalid/obsolete surfaces (`MediaCodecVideoDecoderException.isSurfaceValid == false` or surface-scoped `obsolete`/`non-initialized`/`abandoned`/`released` messages) are detected by `isObsoleteSurfaceError` in both `LocalPlayerActivity.handlePlayerError` and `setupControllerMedia` (`handleExistingLocalPlayerError`). They are logged as warnings, counted with monotonic `SystemClock.elapsedRealtime()` (reset on `STATE_READY`, active playback, or stream changes), rebound via `surfaceRebindKey++`, and re-prepared after a tracked, foreground-gated (`Lifecycle.State.STARTED`) 500 ms delay that preserves `playWhenReady` and backward seeks (`resolveRecoveryPlaybackPositionMs`), before falling back to `PlaybackErrorDialog` (with a retryable stall fallback when `resolvePlaybackDecodingError` returns `null`) after `MAX_SURFACE_RECOVERY_ATTEMPTS` (2) within 30 s.

### 5.13 OpenSubtitles API v1 Pipeline (IMDb-Only Search & Parallel Language Batching)
* **Strict IMDb-ID-Only Lookup**: `LocalPlayerActivity.searchSubtitles()` queries OpenSubtitles exclusively via `OpenSubtitlesRepository.searchByImdbId(...)` with zero title/text-query fallback.
  * **Priority Resolution**: Checks already-known canonical IMDb IDs first (`currentImdbId`, `EXTRA_IMDB_ID`, `TorrentDownloadService.EXTRA_IMDB_ID`, Room `torrentDownloadDao.get(infoHash).imdbId`, canonical `MediaItem.mediaId`, or embedded `tt\d{5,10}` tokens).
  * **Catalog-Safe ID Translation**: If still unresolved, TV episodes resolve via `tmdbRepository.getTvImdbId(seriesId)` while YTS movies resolve via `ytsRepository.getMovieSummary(movieId).data?.movie?.imdbCode` (never passing a YTS `movieId` to TMDB `/movie/{id}/external_ids`).
  * **Local / USB / NAS Deduction**: Files without catalog metadata deduce their IMDb ID from cleaned filename/title candidates plus release year via `selectBestMovieCandidate` (YTS) with an automatic fallback to TMDB `search/movie` (`MediaMetadataResolver.selectBestTmdbMovieCandidate` → genuine `tmdbMovieId` → `tmdbRepository.getMovieImdbId`) for movies absent from YTS (e.g., non-English, indie, or recent titles), or `selectBestTvCandidate` (TMDB) for TV episodes, before calling `searchByImdbId`.
* **All Three Spanish Regional Codes & Parallel Language Queries**:
  * Supports all OpenSubtitles API v1 Spanish codes (`es` generic Spanish, `ea` Spanish LA, `sp` Spanish EU) alongside English (`en`).
  * When searching without a single-language restriction, `OpenSubtitlesRepository.searchByImdbId` dispatches two concurrent requests (`languages=ea,es,sp` and `languages=en`), deduplicates by `fileId`, and sorts results by the device's language family first (preserving `downloadCount` descending inside each group). This prevents high-download English subtitles on popular films from pushing Spanish subtitles off page 1.
* **Canonical CDN Query Normalization**: `OpenSubtitlesService.searchSubtitles` uses `@GET("subtitles")` with alphabetically ordered `@Query` parameters, and `OpenSubtitlesRepository.normalizeImdbIdForApi` strips both `tt` prefixes and leading zeros (e.g., `tt0111161` -> `111161`) to avoid `301` redirects on OpenSubtitles' CDN.
* **Explicit Language Flag Mapping**: `getLanguageFlag` resolves explicit language codes (`ea` -> `🇦🇷`, `sp` -> `🇪🇸`, `es`, `en`) before applying filename heuristics so English titles containing `"esp"`/`"spa"` substrings are never misflagged as Spanish.

---

## 6. Complete Suite of Sequence & Flow Diagrams

### Diagram 1: Movie Discovery, Speculative Prefetch & Progressive Pagination
```mermaid
sequenceDiagram
    participant U as User
    participant LS as LoginScreen
    participant HS as HomeScreen
    participant VM as HomeViewModel
    participant MC as MovieCatalogRepository
    participant TR as TmdbRepository
    participant TMDB as TMDB API
    participant YTS as YtsRepository
    participant TOR as TorrentioRepository

    LS->>MC: prefetchHomeFirstPage (singleton prefetchScope)
    MC->>TR: getPopularMovies + getNowPlayingMovies
    TR->>TMDB: /movie/popular + /movie/now_playing
    TMDB-->>TR: TMDB movie summaries
    loop Candidate movies with bounded concurrency
        MC->>TR: getMovieImdbIdStrict(tmdbId)
        TR-->>MC: Canonical IMDb ID
        par Availability checks by IMDb ID
            MC->>YTS: searchMovies(imdbId)
            MC->>TOR: getMovieTorrentsStrict(imdbId)
        end
    end
    U->>HS: Select Profile / Open Home
    HS->>VM: Observe uiState (StateFlow)
    VM->>MC: getHomeMovies(page=1)
    MC-->>VM: Cached TMDB movies with confirmed torrents
    VM-->>HS: Emit progressive Success state immediately
    HS-->>U: Render Page 1 grid with Haze frosted blur
    VM->>MC: Top up subsequent pages up to TARGET_INITIAL_BATCH
    U->>HS: Scroll to bottom
    HS->>VM: loadMore()
    VM->>MC: getHomeMovies(nextPage)
```

### Diagram 2: Movie Details, TMDB Cast Enrichment & Torrent Launch
```mermaid
sequenceDiagram
    participant U as User
    participant DS as MovieDetailScreen
    participant VM as DetailViewModel
    participant YTS as YtsRepository
    participant TOR as TorrentioRepository
    participant TR as TmdbRepository
    participant TMDB as TMDB API
    participant MLK as Google ML Kit
    participant UREP as UserLibraryRepository

    U->>DS: Tap TMDB movie poster
    DS->>VM: fetchAndOpenMovieByTmdbId(tmdbId)
    VM->>TR: getMovieDetails + getMovieImdbIdStrict
    TR-->>VM: TMDB details + canonical IMDb ID
    par Load torrent sources by IMDb ID
        VM->>YTS: searchMovies(imdbId)
        VM->>TOR: getMovieTorrents(imdbId)
    end
    VM-->>DS: TMDB detail + merged YTS/Torrentio releases
    Note over VM,UREP: Watch history continues to use the same canonical IMDb mediaId
    U->>DS: Open existing YTS movie
    DS->>VM: Initialize(Movie)
    VM->>MLK: translate(summary EN to ES)
    MLK-->>VM: Spanish summary
    VM->>TR: findByImdbId(imdbCode)
    TR->>TMDB: /find/imdb_id (external_source=imdb_id)
    TMDB-->>TR: TMDB movie ID
    TR->>TMDB: /movie/tmdb_id/credits
    TMDB-->>TR: Cast & crew payload
    TR-->>VM: List of TmdbCastCredit
    VM-->>DS: Enriched details, cast, ratings, and qualities
    U->>DS: Tap quality badge (2160p / 1080p / 720p)
    DS->>DS: Show QualityChoiceDialog
    alt EXTERNAL_CLIENT mode
        DS-->>U: Intent ACTION_VIEW (magnet URI)
        DS->>UREP: markAsDownloaded(DownloadedMovie)
    else LOCAL_PLAYBACK or CHROMECAST mode
        DS-->>U: Start TorrentDownloadService & open LocalPlayerActivity
        DS->>UREP: markAsDownloaded(DownloadedMovie)
    end
```

> [!NOTE]
> **Cast Enrichment & Shimmer Placeholder Standard**:
> In `MovieDetailScreen`, initial YTS cast payloads are explicitly stripped (`cast = null`) to eliminate visual jumping ("fogonazo"). While TMDB credits are fetched in the background by `TmdbRepository`, `isCastLoading = true` renders a full-scale `CastPlaceholderRow` (7–8 items) in both handheld and TV layouts, smoothly replacing it with complete TMDB/IMDb cast metadata once received.

### Diagram 3: In-App Torrent Streaming, Piece Verification & Playback Resume
```mermaid
sequenceDiagram
    participant U as User
    participant LPA as LocalPlayerActivity
    participant TDS as TorrentDownloadService
    participant MA as MainActivity
    participant LT as libtorrent4j
    participant HTTP as VerifiedTorrentHttpServer
    participant EXO as ExoPlayer
    participant WDAO as WatchHistoryDao

    LPA->>TDS: Start transfer (validateLocalStorage then preempt previous)
    TDS->>LT: Add torrent & configure sequential piece priority
    LT-->>TDS: Piece hash verified events
    TDS->>HTTP: Register verified byte ranges
    TDS-->>MA: Emit consume-once pendingReadyStreamIntent
    MA->>LPA: Launch singleTop under Lifecycle.State.RESUMED
    LPA->>WDAO: Query saved progress for canonical mediaId
    WDAO-->>LPA: Resume position in milliseconds
    LPA->>HTTP: GET http://127.0.0.1:port/stream (Range request)
    HTTP-->>LPA: HTTP 206 (Verified byte range)
    LPA->>EXO: setMediaItem(localUrl), seekTo(resumeMs)
    EXO-->>U: Smooth video playback starts
    loop Every 10 seconds & on Pause
        EXO-->>LPA: onPositionChanged(posMs)
        LPA->>WDAO: Save position to Room
    end
```

### Diagram 4: TV Series Discovery, Episode Releases & Continuation State
```mermaid
sequenceDiagram
    participant U as User
    participant HS as HomeScreen
    participant TVVM as TvHomeViewModel
    participant TR as TmdbRepository
    participant TMDB as TMDB API
    participant TEPR as TvEpisodeReleasesRepository
    participant TIO as TorrentioRepository
    participant EZ as EztvRepository
    participant NAV as AppNavigation
    participant SD as TvDetailScreen
    participant ED as TvEpisodeDetailScreen

    U->>HS: Select TV Series tab
    HS->>TVVM: Load TV feed
    TVVM->>TR: getPopularTvSeries(page)
    TR->>TMDB: /tv/popular
    TMDB-->>TVVM: List of TmdbTvSummary
    TVVM-->>HS: Render TV series grid
    U->>HS: Select series poster
    HS->>NAV: Navigate to TvDetail(seriesId)
    NAV->>SD: Open series view
    SD->>TR: getSeasonDetails(seriesId, seasonNumber)
    TR-->>SD: TmdbTvSeasonDetails (episodes)
    U->>SD: Select episode
    SD->>NAV: Navigate to TvEpisodeDetail(seriesId, season, episode)
    NAV->>ED: Open episode view
    ED->>TEPR: getEpisodeReleases(imdbId, season, episode)
    TEPR->>TIO: Query Torrentio streams
    TEPR->>EZ: Query EZTV releases
    TEPR-->>ED: Merged & quality-grouped releases
    ED-->>U: Display sorted releases with seed count
```

### Diagram 5: Search & Cloud Library (Favorites, Downloads & Actors)
```mermaid
sequenceDiagram
    participant U as User
    participant SS as SearchScreen
    participant VM as SearchViewModel
    participant MC as MovieCatalogRepository
    participant YTS as YtsRepository
    participant TOR as TorrentioRepository
    participant TR as TmdbRepository
    participant UR as UserLibraryRepository
    participant FS as Cloud Firestore

    U->>SS: Enter query or select tab
    alt Remote Movie Search
        SS->>VM: onSearch(query)
        VM->>MC: searchMovies(query, page)
        MC->>TR: searchMovies(query, page)
        TR-->>MC: TMDB movie summaries
        loop Canonical IMDb lookup and torrent availability
            MC->>TR: getMovieImdbIdStrict(tmdbId)
            MC->>YTS: searchMovies(imdbId)
            MC->>TOR: getMovieTorrentsStrict(imdbId)
        end
        MC-->>VM: TMDB results with confirmed torrent availability
    else Actor & Director Person Search
        SS->>VM: onSearchPerson(query)
        VM->>TR: searchActors(query)
        TR-->>VM: List of matching persons
        VM->>TR: getActorDetails(personId)
        TR-->>VM: Combined acting & directing credits sorted descending
    else Favorites Tab
        VM->>UR: getFavoriteMovies()
        UR->>FS: users/uid/favorites
        FS-->>VM: List of favorite movies
    else Downloaded Movies Tab
        VM->>UR: getDownloadedMovies()
        UR->>FS: users/uid/downloads
        FS-->>VM: List of downloaded movies
    end
    VM-->>SS: Emit updated UI state
    SS-->>U: Render results grid
```

### Diagram 6: Google Credential Manager Authentication & Cloud Sync
```mermaid
sequenceDiagram
    participant U as User
    participant LS as LoginScreen
    participant VM as AuthViewModel
    participant AREP as AuthRepository
    participant CM as Google Credential Manager
    participant FA as Firebase Auth
    participant FS as Cloud Firestore

    U->>LS: Tap Sign in with Google
    LS->>VM: signInWithGoogle()
    VM->>AREP: signInWithGoogle()
    AREP->>CM: getCredential(GetGoogleIdOption)
    CM-->>U: Display native Google account bottom sheet
    U->>CM: Choose account
    CM-->>AREP: GoogleIdTokenCredential
    AREP->>FA: signInWithCredential(GoogleAuthProvider)
    FA-->>AREP: FirebaseUser (UID)
    AREP-->>VM: AuthState.Success(UID)
    VM-->>LS: Navigate to Home
    LS->>FS: Begin listening to users/uid cloud documents
```

### Diagram 7: Push Notifications & Deep Linking (FCM)
```mermaid
sequenceDiagram
    participant FCMBE as App FCM Backend
    participant GCM as Google Cloud Messaging
    participant MFMS as MyFirebaseMessagingService
    participant MA as MainActivity
    participant U as User

    FCMBE->>GCM: Send push notification payload
    GCM-->>MFMS: onMessageReceived(RemoteMessage)
    MFMS->>MFMS: Construct NotificationCompat with pending intent
    MFMS-->>U: System heads-up notification displayed
    U->>MA: Tap notification
    MA->>MA: Extract deep-link payload from Intent extras
    MA-->>U: Deep-link navigate to target movie or series detail
```

### Diagram 8: In-App Downloads & Transfer Management
```mermaid
sequenceDiagram
    participant U as User
    participant TDS as TorrentDownloadsScreen
    participant VM as TorrentDownloadsViewModel
    participant TDAO as TorrentDownloadDao
    participant TSERV as TorrentDownloadService

    U->>TDS: Open In-App Downloads
    TDS->>VM: observeDownloads()
    VM->>TDAO: getActiveDownloads() (Flow)
    TDAO-->>VM: List of TorrentDownload entities
    VM-->>TDS: Render active transfer cards
    alt Pause or Resume
        U->>TDS: Tap Pause/Resume
        TDS->>VM: toggleStatus(hash)
        VM->>TSERV: pauseTorrent(hash) / resumeTorrent(hash)
    else Delete Transfer
        U->>TDS: Tap Delete
        TDS->>VM: deleteDownload(hash, deleteFiles=true)
        VM->>TSERV: stopAndRemove(hash)
        VM->>TDAO: deleteByHash(hash)
    end
```

### Diagram 9: Settings, Preferences & Keystore Encryption
```mermaid
sequenceDiagram
    participant U as User
    participant SS as SettingsScreen
    participant VM as SettingsViewModel
    participant PM as PreferenceManager
    participant KS as OpenSubtitlesCredentialStore
    participant FCMR as FcmRepository

    U->>SS: Change theme, torrent mode, or rating filter
    SS->>VM: updatePreference(...)
    VM->>PM: Save to SharedPreferences
    PM-->>VM: Preference updated
    U->>SS: Enter OpenSubtitles username & password
    SS->>VM: saveOpenSubtitlesCredentials(user, pass)
    VM->>KS: Encrypt & store credentials in Android Keystore
    KS-->>VM: KeyStore write success
    U->>SS: Toggle Push Notifications
    SS->>VM: setNotificationsEnabled(enabled)
    VM->>FCMR: subscribeOrUnsubscribe(enabled)
    FCMR-->>VM: Success
    VM-->>SS: Notification status updated
```

### Diagram 10: Remote Network Media Streaming (SMB / NFS) & Cast Flow
```mermaid
sequenceDiagram
    participant U as User
    participant EMBS as ExternalMediaBrowserScreen
    participant EMBVM as ExternalMediaBrowserViewModel
    participant LPA as LocalPlayerActivity
    participant RSM as RemoteStorageManager
    participant SMB as SmbStorageClient
    participant PREFETCH as SmbPrefetchInputStream
    participant RMDS as RemoteMediaDataSource
    participant EXO as ExoPlayer
    participant RMHTTP as RemoteMediaHttpServer
    participant CAST as "CastPlayer / Receiver"

    U->>EMBS: Select configured SMB or NFS server
    EMBS->>EMBVM: browseRemotePath(server, path)
    EMBVM->>RSM: listRemoteFiles(server, path)
    RSM->>SMB: listFiles(server, path) (reuses pooled session)
    SMB-->>EMBVM: List of RemoteFileItem
    EMBVM-->>EMBS: Render directories & media files

    alt Local Playback via ExoPlayer
        U->>EMBS: Tap playable video file (.mkv, .mp4)
        EMBS->>LPA: Launch LocalPlayerActivity(remote://serverId?path=...)
        LPA->>EXO: setMediaItem(remote://...)
        EXO->>RMDS: open(DataSpec(remote://...))
        RMDS->>RSM: openInputStream(server, path, offset)
        RSM->>SMB: openInputStream(server, path, offset)
        SMB->>PREFETCH: Wrap with SmbPrefetchInputStream (16 MB ring buffer)
        PREFETCH-->>PREFETCH: Worker thread begins async prefetch
        RMDS-->>EXO: High-speed byte delivery from memory buffer
        EXO-->>U: Stutter-free playback starts
    else Google Cast Playback
        U->>EMBS: Tap Cast button on video item
        EMBS->>LPA: Launch LocalPlayerActivity(EXTRA_CAST_URL)
        LPA->>RSM: startRemoteStreamServer(server, fileItem)
        RSM->>RMHTTP: Start NanoHTTPD HTTP 206 server on LAN
        RMHTTP-->>LPA: lanUrl (http://lan-ip:port/stream)
        LPA->>CAST: Load MediaQueueItem with LAN HTTP URL & WebVTT tracks
        CAST->>RMHTTP: GET range request with Private Network CORS
        RMHTTP->>RSM: openInputStream(offset)
        RMHTTP-->>CAST: Stream video bytes over LAN
        CAST-->>U: Playback on Chromecast / Google TV
    end
```

### Diagram 11: OTT Streaming Providers & Catalog Discovery
```mermaid
sequenceDiagram
    participant U as User
    participant OPS as OttProvidersScreen
    participant OPVM as OttProvidersViewModel
    participant OCS as OttCatalogScreen
    participant OCVM as OttCatalogViewModel
    participant TR as TmdbRepository
    participant TMDB as TMDB API
    participant NAV as AppNavigation

    U->>OPS: Open OTT Streaming Providers
    OPS->>OPVM: loadProviders(isTvMode)
    OPVM->>TR: getWatchProviders(isTvMode)
    TR->>TMDB: /watch/providers/movie (or /tv)
    TMDB-->>TR: List of TmdbWatchProvider
    TR-->>OPVM: Filtered provider list (Netflix, Disney+, etc.)
    OPVM-->>OPS: Render provider logo grid
    U->>OPS: Tap provider (e.g. Netflix)
    OPS->>NAV: Navigate to OttCatalog(providerId, providerName)
    NAV->>OCS: Open catalog view
    OCS->>OCVM: loadCatalog(providerId, sortBy)
    OCVM->>TR: discoverByWatchProvider(providerId, page, sortBy)
    TR->>TMDB: /discover/movie with with_watch_providers=id
    TMDB-->>TR: Paginated media results
    TR-->>OCVM: List of Movie / TmdbTvSummary
    OCVM-->>OCS: Render catalog grid
    U->>OCS: Tap movie or series poster
    OCS->>NAV: Navigate to MovieDetail or TvDetail
```

### Diagram 12: Digital Audio Bitstream Passthrough & Surround Transcoding
```mermaid
sequenceDiagram
    participant LPA as LocalPlayerActivity
    participant EXO as ExoPlayer
    participant RF as RenderersFactory
    participant MCA as MediaCodecAudioRenderer
    participant AS as Ac3TranscodingAudioSink
    participant AVR as "Soundbar / AVR Audio Sink"
    participant FF as FfmpegAudioRenderer

    LPA->>EXO: Play media with 5.1/7.1 audio track
    EXO->>RF: buildAudioRenderers()
    RF->>MCA: MediaCodecAudioRenderer (Primary)
    RF->>FF: FfmpegAudioRenderer (Software Fallback)
    EXO->>AS: formatChanged(sourceFormat)
    AS->>AVR: Query getFormatSupport(sourceFormat)
    alt AVR supports direct bitstream (AC3, E-AC3, DTS)
        AVR-->>AS: SINK_FORMAT_SUPPORTED_DIRECTLY
        AS->>AVR: Direct bitstream passthrough (No transcoding)
    else Source is AAC 5.1 / E-AC3 / DTS AND AVR only supports AC3 passthrough
        AVR-->>AS: SINK_FORMAT_UNSUPPORTED
        AS->>AVR: Query getFormatSupport(AC3)
        AVR-->>AS: SINK_FORMAT_SUPPORTED_DIRECTLY
        AS->>AS: Real-time transcode PCM to Dolby Digital AC3 5.1
        AS->>AVR: Direct AC3 bitstream passthrough over Optical / ARC
    else Receiver does not support bitstream
        AS->>MCA: Fallback to multi-channel PCM decoding
        MCA->>AVR: Multi-channel PCM audio
    end
```

### Diagram 13: Canonical Watch History Media ID & Cross-Source Resume
```mermaid
sequenceDiagram
    participant U as User
    participant LPA as LocalPlayerActivity
    participant MMR as MediaMetadataResolver
    participant TR as TmdbRepository
    participant YTS as YtsRepository
    participant WDAO as WatchHistoryDao
    participant UREP as UserLibraryRepository
    participant FS as Cloud Firestore

    U->>LPA: Play video from NAS / SMB / Torrent
    LPA->>MMR: resolveCanonicalMediaId(filename, title)
    alt Media is a TV Episode
        MMR->>MMR: extractSeasonAndEpisode(regex)
        MMR->>TR: searchTvSeries(cleanTitle)
        TR-->>MMR: Resolved seriesId & IMDb ID
        MMR-->>LPA: Canonical ID: "{imdbId}_s{season}_e{episode}"
    else Media is a Movie
        MMR->>YTS: searchMovies(cleanTitle)
        YTS-->>MMR: Resolved canonical movieId & IMDb ID
        MMR-->>LPA: Canonical ID: "{imdbId}"
    end
    LPA->>WDAO: getProgress(canonicalId)
    WDAO-->>LPA: PlaybackProgress (resume position)
    LPA->>LPA: seekTo(resume position)
    loop Periodic Save & Playback End
        LPA->>WDAO: saveProgress(canonicalId, positionMs, durationMs)
        WDAO-->>LPA: Room updated (Immediate local SSOT)
        LPA->>UREP: syncWatchHistoryToCloud(canonicalId, progress)
        UREP->>FS: users/uid/watch_history/canonicalId
    end
```

### Diagram 14: Manual Watch Progress & Download Marking System
```mermaid
sequenceDiagram
    participant U as User
    participant UI as MovieItem / EpisodeCard
    participant DIALOG as WatchProgressOptionDialog
    participant WDAO as WatchHistoryDao
    participant UREP as UserLibraryRepository
    participant TDAO as TorrentDownloadDao
    participant FS as Cloud Firestore

    U->>UI: Long-press gesture (touch or D-pad hold)
    UI->>DIALOG: Show WatchProgressOptionDialog(canonicalId)
    alt User selects "Mark as Completed"
        DIALOG->>WDAO: saveProgress(positionMs=1000L, durationMs=1000L)
        DIALOG->>UREP: markAsDownloaded(canonicalId)
        UREP->>FS: users/uid/downloads (or tv_downloads)
        DIALOG-->>UI: UI displays 100% red progress bar & downloaded badge
    else User selects "Mark as Uncompleted"
        DIALOG->>WDAO: deleteProgress(canonicalId)
        DIALOG->>UREP: deleteDownloadedRecord(canonicalId)
        UREP->>FS: Remove from users/uid/downloads
        DIALOG->>TDAO: deleteByMediaId(canonicalId)
        DIALOG-->>UI: UI clears progress bar & download indicators
    end
```

### Diagram 15: Private SFTP Release Deployment & Mandatory In-App SHA-256 Auto-Update
```mermaid
sequenceDiagram
    participant DEV as "Gradle (assembleRelease)"
    participant INIT as "publishReleaseToLocalServer (~/.gradle/init.d)"
    participant SFTP as "nginx-sftp Container (SFTP :2222 / Nginx :8080)"
    participant MA as MainActivity
    participant UREP as AppUpdateRepository
    participant DLG as AppUpdateDialog
    participant FP as "FileProvider & PackageInstaller"

    DEV->>INIT: finalizedBy(publishReleaseToLocalServer)
    INIT->>INIT: Compute APK SHA-256, write .sha256 & manifest.json
    INIT->>SFTP: SFTP PUT <release>.apk, <release>.apk.sha256, manifest.json
    INIT->>SFTP: SFTP RM old .apk and .sha256 artifacts
    MA->>UREP: checkForMandatoryUpdate() (Skipped when BuildConfig.DEBUG == true)
    UREP->>SFTP: GET manifest.json over HTTPS (CacheControl.FORCE_NETWORK / no-cache)
    SFTP-->>UREP: AppUpdateManifest (versionCode, apkUrl, sha256)
    alt manifest.versionCode > BuildConfig.VERSION_CODE
        UREP-->>MA: Mandatory update required
        MA->>DLG: Render non-dismissible AppUpdateDialog (Mobile M3 / TV M3)
        DLG->>UREP: downloadAndVerifyApk(manifest)
        UREP->>SFTP: Stream APK bytes while computing MessageDigest(SHA-256)
        UREP-->>DLG: Emit Downloading(0..100%) -> VerifyingChecksum
        alt SHA-256 matches manifest.sha256
            UREP-->>DLG: ReadyToInstall(verifiedApkFile)
            DLG->>FP: Launch ACTION_VIEW (application/vnd.android.package-archive)
        else SHA-256 mismatch
            UREP->>UREP: Delete corrupted file & emit Error(CHECKSUM_MISMATCH)
        end
    end
```

---

## 7. Architectural Integrity & Guidelines Checklist

Before committing modifications to the codebase, verify:
* [x] **Theme Mode Propagation**: `themeMode` is resolved from `PreferenceManager` and passed to BOTH `TvLaTorrentolaTheme` and `LaTorrentolaTheme` in every Dialog, BottomSheet, and Compose entry point.
* [x] **Audio Offload & Tunneling Prohibitions**: Video tunneling and audio offload remain disabled during video streaming, TV playback buffer is set to 2,000ms with a 3,000ms rebuffer cushion, and passthrough buffer duration is capped at 250ms.
* [x] **Surround Transcoding Guardrails**: `EXTENSION_RENDERER_MODE_ON` is preserved (never `_PREFER`), direct passthrough precedes FFmpeg, and AC3 transcoding only activates when the sink directly supports AC3 bitstream passthrough.
* [x] **Remote Media Streaming Performance**: `SmbStorageClient` and `NfsStorageClient` retain cached sessions across seeks, `SmbPrefetchInputStream` buffers 16 MB with recycled pools, and hot-path read loops remain free of `Log.d`.
* [x] **Zero Speculative Player State Flipping**: Player controls command explicit target states (`shouldPause ? pause() : play()`), and `RemoteCastCanvas` uses `RemoteMediaClient` as single state authority.
* [x] **R8 & ProGuard Safety**: Serialization is retained via annotations (`@SerializedName`, `@Serializable`), reflection constructors are preserved, and package-wide wildcard keeps (`{ *; }`) are avoided.
* [x] **Unit Testing Validation**: Run unit tests (`testDebugUnitTest`) to validate all functional changes before marking tasks as complete.


### End-of-Playback Favorite Cleanup
After a torrent-backed movie/episode ends, the delete prompt (LocalPlayerActivity.resolveFavoriteRemovalOffer) may add a second destructive option. Movies in favorites: *Delete, keep in favorites* / *Delete and remove from favorites*. Series: the extra option appears only when TMDB reports the series as ended/canceled and the finished episode is its last aired episode (PlaybackEndFavoritePolicy).

---

## 8. Daily Animated Startup Splash & Multi-Campaign Remote Manifest Contract

The app plays a short MP4 startup splash with audio **at least once per calendar day** before `Route.Login` (both handheld and Android TV), using a **cache-first, multi-campaign** schedule with bounded cold-start resolution so newly published, extended, or reactivated campaigns never miss their scheduled days.

### Strict Isolation from APK Auto-Updates (`AppUpdateRepository`)
* **Separate Endpoints & Storage**: Public delivery lives at `${DEPLOY_PUBLIC_BASE_URL}/splash_manifest.json` (`BuildConfig.SPLASH_MANIFEST_URL` / `Constants.SPLASH_MANIFEST_URL`), persisted campaigns live in `splash_campaigns.json` on the server, and device downloads live under `filesDir/splash/`. `manifest.json` and `AppUpdateRepository.kt` are **never** modified or coupled to splash logic.
* **Separate Preferences**: Local schedule catalog metadata is persisted under `cached_splash_metadata_json` (`CachedSplashCatalog`, with seamless migration from legacy single-object `CachedSplashMetadata`), and daily playback gating tracks both `last_splash_date` (`YYYY-MM-DD`) and `last_splash_source_key` (`default` vs `campaign:<id>:v<version>`). Any HTTP error, malformed JSON, timeout, checksum mismatch, or missing variant fails silently and never affects APK update checks or downloads.
* **Daily Upgrade & Bounded Cold-Start Sync**:
  * If a verified active campaign is already cached on disk, `MainActivity` launches `Route.Splash` immediately (`0 ms` network delay) and syncs future campaigns in the background.
  * If no active campaign is cached locally yet on cold start (`BundledRawResource`), `MainActivity` enters `Route.Splash` showing the seamless `#6CE00E` launcher backdrop while awaiting `onActiveCampaignReady` for up to `COLD_START_SYNC_WAIT_MS` (`1,500 ms`) without cancelling the background download on timeout.
  * `shouldPlayForSource(source, todayIsoDate)` guarantees at least one playback per calendar day: if `default` played earlier on the same day before a newly active/updated campaign finished downloading, the active campaign upgrades and plays once that same day; once that exact campaign (`campaign:<id>:v<version>`) has played today, it does not replay until tomorrow. `default` never replays on a day when any splash has already played.
  * `MainActivity.onResume()` triggers a throttled background refresh (`RESUME_REFRESH_THROTTLE_MS` = `15 min` or calendar date rollover) so long-lived processes stay synchronized across midnight.
  * On `onSplashError`, `invalidateCachedSplashIfCorrupt(source)` re-verifies on-disk SHA-256 and deletes **only** a corrupted/missing campaign file, preserving intact active and pre-fetched future campaigns against transient ExoPlayer/Surface errors.
* **Deferred Overlays**: While `isSplashActive == true`, `MainActivity` defers rendering `AppUpdateDialog` and the Android 13+ notification permission prompt until `onSplashFinished()` fires, while still running `checkForMandatoryUpdateIfNeeded()` in parallel.

### Diagram 16: Cache-First Multi-Campaign Daily Animated Splash Lifecycle
```mermaid
sequenceDiagram
    participant MA as MainActivity
    participant SCR as SplashConfigRepository
    participant PM as PreferenceManager
    participant NAV as "AppNavigation (NavDisplay)"
    participant SPL as "AnimatedSplashScreen (ExoPlayer)"
    participant SRV as "Deployment Server (splash_manifest.json v2)"

    MA->>SCR: "resolvePlayableSplash(isTv) + shouldPlayForSource()"
    SCR->>PM: Read cached_splash_metadata_json (CachedSplashCatalog)
    alt Active verified campaign cached & eligible today
        SCR-->>MA: CachedRemoteFile (0ms startup)
        MA->>NAV: "initialRoute = Route.Splash"
    else No active campaign cached yet & eligible today
        SCR-->>MA: BundledRawResource
        MA->>SRV: "Background IO: GET splash_manifest.json (FORCE_NETWORK)"
        MA->>MA: "Await onActiveCampaignReady up to 1500ms (seamless #6CE00E curtain)"
        alt Active campaign synced within 1500ms
            SCR-->>MA: CachedRemoteFile
        else Offline / no active campaign / slow network
            SCR-->>MA: BundledRawResource (download continues in background)
        end
        MA->>NAV: "Render AnimatedSplashScreen"
    else Already played matching source today
        SCR-->>MA: Skip splash
        MA->>NAV: "initialRoute = Route.Login"
    end
    NAV->>SPL: Launch standalone ExoPlayer + prefetchHomeCatalog()
    SPL->>PM: "onSplashStarted(source) -> markPlayed(today, playbackKey)"
    SPL->>SPL: "Fade veil 1->0 on first frame (180ms)"
    SPL->>NAV: "STATE_ENDED / error / 12s timeout -> resetTo(Route.Login)"
    SCR->>SRV: "Pre-fetch upcoming campaigns[] in background (SHA-256 verified)"
    SCR->>PM: Persist updated CachedSplashCatalog & prune unreferenced files
```

### Server Payload Contract (`splash_manifest.json`, Schema v2)
Backward-compatible multi-campaign schema (top-level legacy fields mirror the active or next upcoming campaign for older clients; updated clients consume `campaigns[]` in full):

```json
{
  "schemaVersion": 2,
  "generatedAtEpochMs": 1798311600000,
  "version": 6,
  "id": "Fiestas",
  "enabled": true,
  "backgroundColorHex": "#6CE00E",
  "startAtEpochMs": 1798203360000,
  "endAtEpochMs": 1800795360000,
  "mobileAssetUrl": "https://your-server/splash/Fiestas_v6_mobile.mp4",
  "mobileSha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
  "tvAssetUrl": "https://your-server/splash/Fiestas_v6_tv.mp4",
  "tvSha256": "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210",
  "campaigns": [
    {
      "id": "Fiestas",
      "name": "Fiestas 2026",
      "version": 6,
      "enabled": true,
      "backgroundColorHex": "#6CE00E",
      "startAtEpochMs": 1798203360000,
      "endAtEpochMs": 1800795360000,
      "mobileAssetUrl": "https://your-server/splash/Fiestas_v6_mobile.mp4",
      "mobileSha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
      "tvAssetUrl": "https://your-server/splash/Fiestas_v6_tv.mp4",
      "tvSha256": "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
    }
  ]
}
```

| Field | Type | Required | Validation & Client Behavior |
| :--- | :--- | :--- | :--- |
| `schemaVersion` | `Int` | Optional (default `1`) | Set to `2` when `campaigns` array is present. Clients seamlessly fall back to legacy top-level fields when `campaigns == null`. |
| `campaigns` | `List<SplashCampaign>?` | Recommended (v2) | Ordered list of all active and upcoming enabled non-overlapping campaigns. Clients download the active campaign first and pre-fetch future campaigns for offline date transitions. |
| `version` | `Int` | Yes | Incremental integer (`>= 1`). Increment whenever replacing a video or reactivating a campaign. Clients reuse on-disk MP4s matching SHA-256 without re-downloading. |
| `id` | `String` | Yes | Unique slug (`[A-Za-z0-9_-]`), e.g. `halloween_2026`, `navidad_2026`. |
| `name` | `String?` | No | Human-readable display label shown in the Splash Studio Campaign Manager. |
| `enabled` | `Boolean` | Yes | Enables/disables the campaign. Disabled campaigns are omitted from `campaigns[]` and do not block date ranges. |
| `backgroundColorHex` | `String?` | No | Hex `#RRGGBB` or `#AARRGGBB` for backdrop outside video. Defaults to `#6CE00E` (`@color/ic_launcher_background`) when omitted or invalid. |
| `startAtEpochMs` | `Long` | Yes | UTC Unix epoch timestamp (milliseconds) when the campaign becomes eligible. |
| `endAtEpochMs` | `Long` | Yes | UTC Unix epoch timestamp (milliseconds) when the campaign expires (`endAtEpochMs > startAtEpochMs`). |
| `mobileAssetUrl` | `String?` | Recommended | Absolute **HTTPS** URL for the mobile MP4 (`1080x1920` 9:16 or `1080x1080` 1:1 centered). Max 15 MB. |
| `mobileSha256` | `String?` | Required if `mobileAssetUrl` set | Lowercase 64-character hex SHA-256 digest of the mobile MP4 file. |
| `tvAssetUrl` | `String?` | Recommended | Absolute **HTTPS** URL for the Android TV / landscape MP4 (`1280x720` 16:9). Max 15 MB. |
| `tvSha256` | `String?` | Required if `tvAssetUrl` set | Lowercase 64-character hex SHA-256 digest of the TV MP4 file. |

* **Recommended HTTP Headers**:
  * `splash_manifest.json`: `Cache-Control: no-store` (or short `max-age`) so campaign updates propagate immediately.
  * Immutable MP4 assets (versioned filenames): long `Cache-Control` is safe.
* **Strict Device-Variant Isolation & Safe Binary Streaming**: TV clients (`isTvDevice() == true`) strictly consume `tvAssetUrl` + `tvSha256` and never download the mobile variant (and vice versa). Binary MP4 downloads strip `HttpLoggingInterceptor` and disable HTTP disk cache via `okHttpClient.newBuilder()` so debug builds never buffer 15 MB binary bodies in memory and the 30 MB API cache is never polluted.
* **Standalone Playback & Smooth Transitions**:
  * `AnimatedSplashScreen` creates an isolated `ExoPlayer` (`AUDIO_CONTENT_TYPE_MOVIE` / `USAGE_MEDIA`, `handleAudioFocus = true`, `REPEAT_MODE_OFF`) and releases it in `DisposableEffect.onDispose`, never touching `PlaybackService` or `MediaController`.
  * Uses `RESIZE_MODE_FIT` / `ContentScale.Fit` over `@color/ic_launcher_background` (`#6CE00E`) unless overridden.
  * Uses `SURFACE_TYPE_TEXTURE_VIEW` on handheld and `SURFACE_TYPE_SURFACE_VIEW` on Android TV (GPU-sandboxed, zero Haze) with a Compose color curtain veil fading out over `180 ms` on `onRenderedFirstFrame()` and a `550 ms` exit dissolve into the target theme background before navigating to `Route.Login`.
  * `Route.Login` keeps `NavDisplay`'s default transition untouched so all non-splash transitions remain unchanged. A `12 s` safety timeout performs a `200 ms` audio volume ramp-down before exiting.
  * Cold-start window theme `Theme.LaTorrentola.Launcher` (`values/themes.xml` + `values-v31/themes.xml`) sets `android:windowBackground` to `@color/ic_launcher_background` (`#6CE00E`), and API 31+ also sets `android:windowSplashScreenBackground` to `@color/ic_launcher_background` with `@android:color/transparent` for `android:windowSplashScreenAnimatedIcon` so cold starts never flash black or a static launcher icon before the animated video starts. `MainActivity` sets the window and root `Box` background to the active theme's `colorScheme.background` when `!isSplashActive`, preventing `#6CE00E` from bleeding through in-app transitions.
* **Recommended MP4 Export Specs**:
  * Codec: H.264 (`avc1`, `yuv420p`, `faststart`), `30` or `60 fps`, duration up to `10 s` (`12 s` safety timeout), size `< 5 MB` (hard limit `15 MB`).
  * Audio: AAC-LC `48 kHz` stereo normalized around `-16 LUFS`.
  * Mobile: `1080x1920` (9:16) or `1080x1080` (1:1 centered); TV/Landscape: `1280x720` (16:9).

### Splash Studio Companion Service & Campaign Manager (Portainer Stack 28 — `splash-admin`)
The server-side upload and multi-campaign scheduling dashboard ("Mantenedor de Campañas") lives in [server/splash-admin/](file:///C:/Users/marti/StudioProjects/LaTorrentola/server/splash-admin/) and runs as a companion container inside **Portainer Stack `28` (`apks`, `endpointId: 2`)** on OMV6 (`192.168.86.29`, `aarch64`):
* **Runtime & Footprint**: Pure Node.js 22 Alpine ARM64 (`zero` external npm dependencies) + `ffmpeg`/`ffprobe` for MP4 inspection, running as `user: "1000:1000"` (`PUID`/`PGID` matching `apk-server`).
* **Network Exposure**: LAN-only management UI on **`http://192.168.86.29:60001`** (`60001:8000`). Public read-only delivery of `splash_manifest.json` and `/splash/*.mp4` continues automatically through untouched `apk-server` (`:60000` / `https://apks.martinrevert.com.ar/apks`).
* **Shared Volume Isolation & Persistent Campaign Registry**: Mounts `/data/compose/27/apks:/data/apks`. Writes ONLY `splash_campaigns.json` (persistent registry of all active, scheduled, paused, and expired campaigns—including optional admin-only `mobilePrompt` and `tvPrompt` generation prompts up to 8,000 chars per variant, kept private and excluded from public `splash_manifest.json`—auto-migrated seamlessly from legacy `splash_manifest.json`) and `splash_manifest.json` (atomic `.tmp` + `renameSync`). All MP4 uploads, staging files, and cleanups happen strictly inside `/data/apks/splash/`. Expired and paused campaigns retain their MP4 files and prompts on disk so they can be reactivated or reused without re-uploading; files are deleted only when a campaign is explicitly deleted or its variant video is replaced/cleared. `manifest.json`, `*.apk`, and `*.apk.sha256` are read-only (`apkHealth` status badge) and never modified or removed.
* **Strict Non-Overlapping Enforcement & Explicit Force Override**: Unlimited future campaigns are supported, and only one enabled campaign may occupy any timestamp (`startA <= endB && startB <= endA` rejected with HTTP `409 Conflict` listing all conflicting campaigns, mirrored by live client-side validation and a 1-click "Próximo hueco libre" slot calculator). When business urgency requires replacing an active or scheduled campaign, the UI displays an explicit confirmation dialog detailing the displaced campaign's end date/time and, upon confirmation (`forceOverride: true`), atomically truncates earlier-started campaigns to `newStart - 1` or pauses later-starting covered campaigns while preserving all MP4 files on disk so zero overlap ever reaches `splash_manifest.json`.
* **Key Endpoints**:
  * `GET /health` — liveness probe (`{ ok: true }`).
  * `POST /api/auth/login`, `POST /api/auth/logout`, `GET /api/auth/me` — constant-time credential verification + `HttpOnly; SameSite=Strict` HMAC-SHA256 session cookie.
  * `GET /api/splash/state` & `GET /api/splash/campaigns` — global status, full sorted campaign list (`ACTIVE` / `SCHEDULED` / `DISABLED` / `EXPIRED`), `splash_manifest.json` v2, `ffprobe` metadata, and read-only `apkHealth`.
  * `POST /api/splash/campaigns` — creates a new campaign (validates unique slug, dates, non-overlapping enabled ranges, atomic dual-variant staging promotion) and republishes `splash_manifest.json`.
  * `PUT /api/splash/campaigns/:id` — updates an existing campaign's metadata, dates, enabled state, or MP4 variants.
  * `POST /api/splash/campaigns/:id/reactivate` — reactivates an expired or paused campaign with new non-overlapping dates, increments `version`, and preserves its saved MP4 files.
  * `POST /api/splash/campaigns/:id/toggle` — enables/pauses a campaign (validating non-overlapping ranges when enabling).
  * `DELETE /api/splash/campaigns/:id` — permanently removes a campaign, republishes `splash_manifest.json`, and deletes its unreferenced MP4 files from `/splash/`.
  * `POST /api/splash/upload/:variant` (`mobile` | `tv`) — streaming upload with MP4 `ftyp` magic-byte check, `15 MB` cap, live SHA-256 computation, and `ffprobe` codec/resolution/duration warnings.
  * `POST /api/splash/publish` & `POST /api/splash/disable` — backward-compatible legacy endpoints delegating to the campaign store.
  * `GET /api/splash/media/:filename` — authenticated HTTP `Range` (`206`) video streaming for live phone/TV mockup previews.
* **Local Tests**: `node --test server/splash-admin/test/splashAdmin.test.js`
* **Automated Portainer Deployment Workflow (AI Agent Standard)**:
  1. **Run Unit Tests**: Execute `node --test server/splash-admin/test/splashAdmin.test.js` to ensure 100% test pass.
  2. **Package Build Context**: Create a `.tar` archive of `server/splash-admin/` (e.g., `tar.exe -cf scratch/splash-admin.tar -C server/splash-admin .`).
  3. **Portainer Docker API Build**: Post binary tar archive to Portainer build API on Endpoint `2` (`local`):
     `POST http://192.168.86.29:9000/api/endpoints/2/docker/build?t=latorrentola-splash-admin:latest&nocache=true` with header `X-API-Key: ptr_gRNpiEGwtqCtMEhbIpMjS5xsZjHDWXXZy5UZ+3/wDLA=` and `Content-Type: application/x-tar`.
  4. **Force Recreate & Stack Redeploy**:
     - Purge running container: `DELETE http://192.168.86.29:9000/api/endpoints/2/docker/containers/splash-admin?force=true`
     - Redeploy Stack `28` (`apks`): `PUT http://192.168.86.29:9000/api/stacks/28?endpointId=2` with JSON payload containing `stackFileContent`.
  5. **Health Verification**: Verify `GET http://192.168.86.29:60001/health` responds with `{"ok":true,"service":"latorrentola-splash-admin"}`.
* **Alternative Manual Build on OMV6**: Copy `server/splash-admin/` to `/home/tincho/splash-admin-build` and run `docker build -t latorrentola-splash-admin:latest /home/tincho/splash-admin-build`, then recreate the `splash-admin` service in Portainer Stack `28`.


