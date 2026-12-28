# La Torrentola 🎬🍿

🌐 **Languages / Idiomas:** **English** | [Español](README.es.md)

Welcome to **La Torrentola**! Your ultimate, unrestricted media hub for Android and Android TV. Crafted from the ground up to deliver a modern, smooth, and cinematic entertainment experience, La Torrentola lets you explore high-definition movie and TV series catalogs, stream torrents instantly without endless waits, connect your home media servers and drives, and seamlessly synchronize your personal library to the cloud with your Google account.

Whether on your phone's touchscreen, your tablet, a foldable device, or comfortably from your living room sofa using your Smart TV remote control, La Torrentola turns any screen into your personal cinema.

---

## ✨ Why You Will Love La Torrentola

* 🚀 **Instant Streaming**: Forget waiting hours for a complete download. The app prioritizes and verifies the initial file segments so your movie or TV episode starts playing in seconds.
* 📺 **Built for Your Television (100% Android TV & Google TV Ready)**: Say goodbye to clumsy virtual cursors. The user interface navigates naturally with your TV remote (D-pad), featuring interactive card scaling, high-contrast inverted player focus controls, smooth progressive time-based D-pad timeline scrubbing (`10s / 30s / 60s`), and large-screen optimized layouts.
* 💎 **Modern Clear Liquid Glass & Transparent Edge-to-Edge Bars (Haze 2.3 + Material 3)**: Enjoy clean, transparent edge-to-edge Material 3 Top App Bars paired with hardware-accelerated backdrop blur behind modal bottom sheets and airy, individual Material 3 Clear Liquid Glass (`GlassStyle.clear.material3`) circular controls on the handheld ExoPlayer that let the live video shine through behind and between every button, while keeping Android TV GPU-sandboxed.
* 📡 **Your Home Cloud (NAS, PC, SMB & NFS)**: Connect directly to shared folders on your Windows PC, Linux home servers, or NAS appliances (Synology, QNAP, TrueNAS, Unraid). Stream your home video collection over Wi-Fi without stuttering!
* ☁️ **Full Google Cloud Synchronization**: Sign in with a single tap. Your favorite movies, followed TV shows, and exact playback progress synchronize across all your phones, tablets, and TVs.
* 🏷️ **Quick Progress Marking**: Finished an episode or movie? Long-press its poster to instantly mark it as "Completed" or "Uncompleted", complete with the streaming industry-standard red progress bar.
* 📱 **Foldable & Small Screen Optimization**: Fully adaptive interface designed with foldable cover screens (Galaxy Z Fold, Pixel Fold) in mind. Enjoy 100% of the information, badges, actions, and torrent options without text clipping or vertical character splitting.
* ▶️ **YouTube-Style Vertical & Fullscreen Player**: When watching on a phone held upright, airy individual clear-glass controls hug the video without heavy bars blocking the frame: individual Back, Subtitles, Cast and "More options" (⋮) circles frame the floating title; independent circular play/pause and ±10s skip buttons float centered on the picture; and a compact glass timestamp capsule, a one-tap **Fullscreen** circle and the unboxed red progress scrubber sit cleanly at the bottom edge. Audio tracks, OpenSubtitles search, subtitle appearance and Stats for nerds are one tap away in the "More options" sheet. Tap Fullscreen to rotate to landscape (and back); in landscape, system status and navigation bars hide automatically in immersive mode while respecting safe cutout and system bar margins so buttons like Cast are never overlapped.
* 🌐 **On-Device Smart Translation**: Using local on-device machine learning, movie summaries are automatically translated into Spanish without consuming mobile data or uploading your reading history to the cloud.
* 🚀 **Ultra-Fast Network, Instant Home Startup & Brotli Compression**: Network communications negotiate modern Brotli (`br`) compression with transparent fallback to `gzip` across APIs and Cloudflare CDNs, reducing JSON and metadata payload sizes by 15–25%. Speculative Home preloading from the profile selector, progressive Page 1 rendering, fast mirror failover, an on-disk HTTP cache, and in-flight request coalescing make browsing feel instantaneous.
* 🍿 **Streaming Platform Explorer (OTT)**: Discover what is trending and streaming on Netflix, Disney+, Max (HBO), Amazon Prime Video, Apple TV+, and more.

---

## 🧭 Everything You Can Do: Comprehensive Feature Guide

### 1. 🎬 Explore Movies in Maximum Definition
* **TMDB-Powered Discovery**: Search movies from TMDB and browse a Home feed combining popular movies and current releases, with both Home sources limited to valid release dates from the last two years through today. TMDB titles and other metadata stay in the device language, while movie and TV posters—including actor filmography credits—use TMDB's English-language response when available; TMDB-backed Favorites refresh their poster in English too. Discovery lists and movie torrent options include only usable WEB, WEBRip, or Blu-ray releases; TS/CAM and unclassified sources do not count. A specific TMDB search can still show a matching poster when no qualifying release is available, while Favorites, Downloads, and Watch History remain unchanged.
* **Favorites Counter**: The Home toolbar shows the exact combined movie and TV-series favorite count in a centered badge that expands for the full number.
* **Quality Filtering**: Browse titles in **4K Ultra HD (2160p)**, **1080p x265 (High Efficiency)**, **1080p Full HD**, and **720p**.
* **Genre Discovery**: Explore Action, Sci-Fi, Comedy, Drama, Horror, Romance, New Releases, or your Previously Watched history.
* **Immersive Movie Details**:
  * Full-screen panoramic backdrop and official movie logo artwork.
  * Localized genre chips directly beneath the movie logo.
  * Detailed plot synopsis translated on the fly.
  * **Aggregated Ratings**: Side-by-side scores from IMDb, Rotten Tomatoes, and Metacritic for informed viewing choices.
  * **Full IMDb/TMDB Cast**: High-fidelity cast members and profile avatars directly from TMDB/IMDb with smooth shimmer loading placeholders, avoiding truncated metadata or visual jumps.
  * **Official Trailers**: Watch official YouTube HD trailers directly inside the app without ads or pop-up interruptions.
* **Cast, Actor & Director Filmographies**: Search any actor, actress, or movie/TV director to explore matching artists via interactive chips with their biography positioned dynamically to the left of the selected artist, and view their complete filmography (both directed and acted works) sorted chronologically.

### 2. 📺 TV Series Season by Season
* **Extensive TV Catalog**: Browse currently airing shows, popular series, and all-time top-rated television.
* **Cinematic Immersive Experience**: Dynamic full-bleed backdrop headers with transparent title logos and directional scrims for both Android TV and handheld devices.
* **Intuitive Season & Episode Navigation**: Pick seasons and episodes with localized titles, air dates, synopsis overviews, and full D-pad remote accessibility on episode hero banners.
* **True Overall Series Progress**: TV series posters across Home, Favorites, and Search display an accurate overall percentage bar computed across all seasons and episodes, eliminating deceptive 100% completion bars from a single played episode. Episode history is matched exclusively by canonical IMDb ID, and stored history is never rewritten. Season 0 specials are tracked individually on their own chips without skewing series-level percentages.
* **Intelligent Upcoming Season & Availability Handling**: If a TV show already lists a future upcoming season without torrents or aired episodes, completed series remain accurately classified as "Watched" until the new episodes air and become available.
* **Smart Next-Episode Detection**: Finished an episode? The app immediately evaluates whether the next episode is ready to stream, still awaiting broadcast, or if the season has concluded.
* **Multi-Release Scraping**: Automatically aggregates the best available torrent releases sorted by peer seed counts for maximum download bandwidth.

### 3. 🍿 Streaming Platform Catalog (OTT Providers)
* Want to know what is hot on your favorite streaming platform?
* Navigate to the **Streaming Providers** section and filter the catalog by network:
  * **Netflix**, **Disney+**, **Max**, **Amazon Prime Video**, **Apple TV+**, and many more.
* Discover popular titles and open their complete details with a single tap.

### 4. ⚡ Instant Playback & Torrent Management
Choose the torrent handling mode in **Settings** that fits your personal workflow:
1. **Direct In-App Playback (Streaming)**: Tap any video quality badge and the built-in media player begins streaming within seconds using our hybrid sliding-window sequential + rarest-first piece pipeline, warm DHT session cache, parallel multi-tracker discovery, and staggered piece deadlines. Reaching over 95% of playback automatically marks the episode or movie as completed, updating season counters and recording it in your downloaded history. Starting playback never prematurely marks an episode or season as completed.
2. **Cast to Smart TV / Chromecast**: Stream the torrent directly to your Google Cast or Android TV receiver on your local Wi-Fi. Over 95% progress automatically marks the item as completed.
3. **External Client Handoff**: Prefer your external torrent app (Flud, LibreTorrent, uTorrent, or Synology DS get)? The app will hand off the magnet link automatically and immediately mark the item as downloaded and 100% completed in your library, keeping your watched history fully synchronized.
* **Integrated Download Manager & Unified Torrent Release Cards**: Both *In-App Downloads* and release cards across Movie Details, Episode Details, and the Next Episode dialog share the same real-time dual **Player** and **Torrent** status rows (shown on release cards once a torrent has local state) and unmistakable icon-only action buttons with distinct icons and colors:
  * **Video Player (`SmartDisplay` / `PauseCircle` / `CastConnected`)**: Plays, pauses, or resumes Chromecast playback immediately when ready/completed, or starts/resumes the download and opens playback cleanly (with single-owner player launching and without duplicate windows) once the startup buffer is verified.
  * **Torrent Transfer (`CloudDownload` / `FileDownloadOff`)**: Starts, pauses, or resumes downloads silently in the background without opening the player (automatically hidden at 100% completion). When resuming a partially downloaded file, cards clearly show local file verification progress (*"Verifying local file (X%)…"*), temporarily lock Play/Transfer buttons to prevent conflicting commands, automatically force tracker & DHT re-announces once verification finishes so peer/seed discovery matches fresh downloads, and display exact failure reasons whenever a transfer cannot proceed.
  * **Delete Partial or Complete (`Delete`)**: Available across Movie Details, Episode Details, Quality Selection dialogs, and In-App Downloads whenever local torrent state exists (partial or complete, including during local file verification), always prompting for confirmation and cleanly removing files and records on the very first tap.
  * **Clean Playback Switching Across Releases**: Starting Play on a different torrent—even another quality or release of the same movie or episode—immediately stops the previous playback and transfer, clears its active player reference so only the newly selected release displays as active/playing, and restores your saved position smoothly.
  * **Android TV Focus Clarity & Reliable Quality Dialog D-Pad Navigation**: When navigating action buttons with the D-pad on Android TV, the enclosing card applies a subtle tonal lift, gentle micro-zoom, soft contrast border (preserving the primary border on the active item), and automatically scrolls the full card into view so titles and status rows stay completely visible. Inside the quality selection dialog, D-pad focus moves reliably between the pinned Close button, scrolled release groups, action buttons (including in External Client mode), and confirmation deletes without getting stuck or losing focus after deleting a torrent.
* **Cost-Efficient Cloud Sync**: Playback progress is recorded every 10 seconds in the fast, local Room database without incurring cloud write bills, syncing snapshots to Firebase Firestore only when playback is paused, stopped, finished, or the player is closed.
* **Seamless Next-Episode Transitions & Floating In-App Picture-in-Picture (PiP)**: When selecting the next episode or using Auto-Play, the choice dialog stays open showing live liquid buffering progress until 100% ready, with a pinned Close button for easy dismissal. Navigate freely around the app while watching via the draggable floating Picture-in-Picture mini-player, which smoothly hands off video surfaces back and forth with fullscreen playback without frozen frames or interruptions.
* **Self-Healing Local Streaming, Instant Seeking & Stability**: The built-in local streaming server (`VerifiedTorrentHttpServer`) actively monitors socket health, prioritizes pieces around your seek bar position on the fly when jumping ahead in a video, and seamlessly resurrects instances if Android TV memory pressure (LMK) or sleep cycles interrupt the connection, recovering playback silently without reporting false-positive errors.
* **Proportional Multi-Layer Timeline Scrubber (ExoPlayer & Google Cast)**: Both the local player (Handheld & Android TV) and the Google Cast controller display a proportional five-layer progress track: **Streaming Red** for played video, **bright white / high-contrast charcoal** for the player's active RAM/receiver cache buffer, **vibrant cyan-teal** for contiguous sequential torrent data downloaded ahead of the buffer, **warm amber-gold** for non-contiguous verified torrent pieces acquired across the file (rarest-first chunks and container tail), and a subtle neutral track for remaining content. When the player consumes its buffer without additional contiguous pieces ahead, the buffer and sequential torrent indicators converge smoothly onto the playhead while verified islands further ahead stay visible.
* **Intelligent Stream Stall Detection & Quick Retry**: If an active stream stalls due to seed exhaustion, network interruption, or socket drop, Media3 stuck buffering detection flags the stall within 2 minutes (instead of freezing indefinitely for 10 minutes) and presents an intuitive dialog with a **Retry** action to restart streaming and re-prepare playback, alongside a clean Close action.
* **Smart Next-Episode Progression**: Filtered multi-stream scraping prevents season pack confusion or re-downloading previously watched episodes when progressing through a series.

### 5. 🏠 Connect Your Home Server (NAS, PC, SMB & NFS)
Have a personal movie collection stored on your computer or home server? La Torrentola connects directly:
* **One-Tap Network Scanner**: Automatically and safely scans your local Wi-Fi network for active SMB (Windows/Samba) and NFS (Linux/NAS) shares using UDP broadcast and subnet discovery.
* **Fast Folder Browsing**: Navigate your media folders with the same speed as local storage.
* **Stutter-Free 4K Streaming**: Powered by our asynchronous 16 MB ring-buffer prefetch engine, eliminating Wi-Fi jitter and playback stalls even on high-bitrate 1080p and 4K media.
* **Cast from NAS to TV**: Stream any video from your home server directly to your Chromecast with one tap.

### 6. 💾 USB Drives & External Storage
* Connect a USB flash drive or portable hard drive to your Android TV box or phone.
* The app automatically detects removable volumes, lets you choose where to save torrent downloads, and plays media files directly from the drive.

### 7. 💬 Tailored Subtitles & Cinema Audio
* **Integrated & Online Subtitles (IMDb-Accurate)**: Use embedded subtitle tracks (MKV/MP4) or search and download matching subtitles on the fly via OpenSubtitles. Searches run strictly by canonical IMDb ID across all three Spanish variants (**Spanish**, **Spanish LA**, and **Spanish EU**) plus **English** in parallel—preventing high-volume English uploads from hiding Spanish subtitles—and automatically deduce the IMDb ID for local, USB, and NAS files.
* **Full Subtitle Styling**: Customize font size, text color, dark background contrast, and time offset synchronization.
* **Smart Surround Audio**:
  * Enjoy multi-channel audio tracks in multiple languages (5.1 and 7.1).
  * Connected to an older soundbar or AVR via optical (SPDIF) or HDMI ARC? The app automatically transcodes multichannel audio to **Dolby Digital (AC3)** so you never experience silent audio or flat stereo downmixes.

### 8. ☁️ Your Library Everywhere You Go (Offline-First & Shared Family TVs)
* **Favorites List**: Bookmark movies and TV shows you plan to watch later, with ultra-smooth 60fps scrolling and instant D-pad navigation powered by an offline-first local TV season schedule cache (`tv_progress_cache`), lightweight metadata enrichment, and precalculated watch progress maps. Includes quick filter chips strictly ordered by workflow priority: **Watching** (default initial view showing in-progress titles), **Unwatched**, **Watched**, **All**, **Movies**, and **TV Series**. Unwatched series skip unnecessary remote lookups, cached shows appear instantaneously with silent background refreshes, and shimmering placeholders display only when fetching uncached metadata so poster counts never jump or shrink abruptly.
* **Home "Watching" Discovery Chips**: Jump back into in-progress media directly from the Home screen. Both Movies and TV Series catalogs include a dedicated "Watching" chip: in Movies, it lists your uncompleted movies in progress; in TV Series, it lists your TV shows with in-progress regular episodes, automatically excluding completed series.
* **Smart Watch History**: The app remembers the exact minute and second where you paused, whether you were streaming a torrent, playing from your NAS, or watching a local file.
* **Fast Offline-First Room Architecture**: Favorites, downloads, TV season progress schedules, and playback progress live locally in Room on your device, delivering instant zero-latency browsing with minimal cloud usage (keeping usage strictly within the Free Tier).
* **Global IMDb Standard & Vendor Independence**: New favorites, downloads, and progress use universal IMDb identifiers (`tt0111161` for movies, `tt0944947_s1_e2` for regular episodes, `tt0944947_s0_e1` for specials), shielding your library from third-party catalog disruptions. TV progress is matched only by the canonical IMDb ID; display titles and numeric catalog IDs are never used as fallbacks. If an older Room favorite has no stored IMDb ID, the app resolves it from that favorite's saved TMDB series ID before matching history.
* **Disney+ Style Avatar Profile Selector ("¿Quién anda ahí?")**: Enjoy an OTT experience every time you launch the app. When saved profiles exist on the device, the app opens directly onto the circular avatar selector without any welcome-screen flash, featuring personalized photos, an Add Profile (`+`) button, and an Edit Profiles management mode to remove unused profiles. Completing login transitions seamlessly to the Home screen with zero profile-screen flickering during exit.
* **Daily Animated Startup Splash & Pre-Scheduled Campaigns (Mobile & TV)**: Guaranteed at least once per calendar day, the app plays a short animated MP4 intro with audio—using separate mobile and Android TV/landscape variants over La Torrentola's signature `#6CE00E` launcher backdrop—before smoothly transitioning into the login or profile selector. When an active campaign is scheduled for the current date, the campaign video plays every day until the campaign finishes (and if the default intro played earlier the same day before sync completed, the active campaign still upgrades and plays once that day); outside active campaigns, the bundled default intro plays once per day. Unlimited non-overlapping future campaigns can be created, edited, persisted (including collapsible per-variant video generation prompts with 1-click clipboard copy), paused, deleted, reactivated from expired campaigns with new dates, or force-replaced via an explicit confirmation dialog when business urgency requires overriding an active campaign from the self-hosted **Splash Studio Campaign Manager** (`:60001` on LAN) without publishing an app update or affecting APK auto-updates.
* **Passwordless Biometric Passkey Unlock**: On handheld devices with fingerprint or screen lock capabilities, tapping any saved profile presents a secure biometric prompt to unlock passwordlessly, entering the home catalog immediately when the session is active or falling back gracefully to Google Sign-In. On Android TV, users navigate smoothly with D-pad focus.
* **Shared TV & Multi-Account Profile Isolation**: Sharing an Android TV or living room Chromecast with family members? The app remembers each authenticated Google account locally. When users switch accounts or log out, their respective watch histories and favorites remain completely preserved and isolated in local storage without wiping the device database.
* **Reliable Cross-Device Cloud Sync**: Finish an episode on your living room Android TV and pick up your phone to see your updated progress right away. On the first sync for an account, the app imports the complete watch history in pages so older records are not missed; later incremental syncs pull only recently modified progress when resuming the app, opening Favorites/Watching, or pulling to refresh. Playback updates remain ultra-efficient.

### 9. 🎙️ Voice Search, Text-To-Speech & Release Notifications
* **Voice Search**: Tap the microphone icon or press the voice button on your TV remote to search for titles naturally without tedious on-screen keyboard typing.
* **Text-To-Speech Summaries**: Listen to movie titles and summaries spoken aloud via an asynchronous, offloaded speech engine designed for zero UI lag across Android TV and mobile devices.
* **New Release Alerts & Smart Navigation**: Receive notifications for hot new releases and jump straight into the movie details with a single tap. Even if you don't have an active session when tapping a notification, the app securely guides you through login and automatically opens the movie details right after!

---

## 📖 Step-by-Step User Guide: How to Accomplish It

### How to watch a movie instantly
1. Open **La Torrentola** and browse the home catalog (or search for a specific title).
2. Tap the movie poster to open its detail screen.
3. Select your preferred video quality badge (**1080p**, **4K**, **720p**).
4. The built-in player opens and playback begins within seconds.
5. Tap the **Subtitles** icon inside the player controls to enable or search for subtitles in your preferred language.

### How to watch a TV series episode by episode
1. On the home screen, select the **TV Series** tab.
2. Select a show, choose the **Season**, and tap the desired **Episode**.
3. View the list of matching releases sorted by speed and pick one to begin streaming.
4. When the episode concludes, the player presents a prompt to proceed straight into the next episode.

### How to connect your home NAS or PC (SMB / NFS)
1. Go to **Settings** ➔ **External media / Network storage** (or tap the storage icon on the top app bar).
2. On **Android 17+**, tap **Allow Access** when prompted to grant **Local Network access** so the app can discover and stream from servers on your Wi-Fi.
3. Tap **Scan Network** to automatically detect local SMB and NFS servers, or tap **Add Server** to manually enter the IP address (e.g. `192.168.1.100`).
4. Choose the protocol (**SMB** for Windows/Samba or **NFS** for Linux/NAS) and enter credentials if your share is password-protected.
5. Browse your shared folders and tap any video file to start streaming.

### How to cast content to your Smart TV / Chromecast
1. Make sure your phone/tablet and your Chromecast/Android TV are connected to the **same Wi-Fi network**.
2. While playing any video in the app (or from the downloads screen), tap the **Cast** icon.
3. On **Android 17+**, grant **Local Network access** (`Allow Access` in the Cast sheet, or via System App Settings if previously denied) so Chromecast and Smart TV devices can be discovered.
4. Select your TV from the device list (or tap **Scan again** if your TV wakes up after opening the sheet).
5. Video and subtitles transfer to the big screen, turning your phone into a remote control with play/pause, seek, and volume adjustments.

### How to mark movies or episodes as watched
* **On mobile/touchscreen**: Long-press any movie poster, season chip, or episode card for one second. From the dialog menu, select **"Mark as completed"**.
* **On Android TV**: Move D-pad focus to the target card and hold down the **OK / Center** button. The options dialog appears to mark as watched or unwatched.
* The 100% red progress bar and completed badge will appear immediately.

---

## 🔒 Privacy & Personal Customization

* **Dark Mode, Light Mode & AMOLED Pure Black**: Pick your preferred visual style in Settings, including an *AMOLED Pure Black* theme engineered for maximum contrast and battery conservation on OLED panels.
* **Language Exclusion Filter**: Automatically hide catalog titles whose original language you prefer not to see.
* **Minimum Rating Threshold**: Configure a minimum IMDb rating score to filter out low-rated releases.
* **Hardware-Backed Security**: Network passwords and subtitle credentials are encrypted and stored inside your device's hardware security module (**Android Keystore**).

---

## 🛠️ Developer Information & Architecture

Are you a software engineer, Android developer, or interested in the technical inner workings of the app?

All technical specifications regarding Clean Architecture, MVI/MVVM patterns, Jetpack Compose, the `libtorrent4j` streaming pipeline, real-time surround audio transcoding (`Ac3TranscodingAudioSink`), native JNI `libnfs` integration, reactive Room/Firestore sync, R8/ProGuard shrinking rules, local JVM unit & Compose D-pad UI testing (**JUnit4**, **MockK**, **Turbine**, **Google Truth**, **Robolectric 4.18.1**, and `androidx.ui.test.junit4`), AI Agent Skills (`.agents/skills` & `.agents/firebase-skills`), and complete Mermaid sequence diagrams are detailed in:

👉 **[Read the Technical Architecture Guide (ARCHITECTURE.md)](ARCHITECTURE.md)** 👈

---

Enjoy the ultimate movie and TV series experience with **La Torrentola**! 🎬✨


### End-of-playback favorite cleanup & exit behavior
When a downloaded favorite movie finishes you can choose *Delete, keep in favorites* or *Delete and remove from favorites*. For series the removal option appears only after the last episode of a series TMDB lists as ended. While files are being deleted, the dialog stays open with a spinner until cleanup finishes. Pressing **Back** on the delete prompt or on the next-episode dialog exits the player immediately with a single press (no double-back needed on TV D-pad). If automatic next-episode playback hits insufficient storage, dismissing the warning reopens the quality selector so you can pick a smaller torrent.
