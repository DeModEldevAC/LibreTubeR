# Changelog

Release notes for this LibreTube fork. The `[build-N]` sections are included in the GitHub release
notes shown by the app's **Check for update** dialog.

## [Unreleased]

## [build-18]

### Fixed
- Activity/fragment memory leaks found with LeakCanary: the player's gesture controller now observes
  fullscreen state with the player view's lifecycle instead of the activity's, so closing the player
  no longer retains the detached player fragment and its view hierarchy.
- Home, Library and Search Suggestions now unregister adapter observers and detach adapters when
  their views are destroyed, preventing detached RecyclerView view trees from being retained by
  fragment-scoped adapters. `_binding` in Search Suggestions is cleared in `onDestroyView()`.

## [build-17]

### Memory and battery
- **Device-aware video buffering** — Media3 now caps its heap buffer target at 48 MB on low-RAM
  phones (20 s back buffer), 80 MB on mid-range phones (60 s back buffer), and 128 MB on
  high-memory phones (120 s back buffer), instead of targeting up to ~210 MB with a 3-minute back
  buffer. This cuts peak heap use and garbage collection; seeking far back re-downloads a little.
- **Smaller image cache** — Coil's decoded-image memory cache is capped at 15% of the regular
  memory class and at most 64 MB (10% / 32 MB on low-RAM), so `largeHeap` no longer inflates it.
- Moved notification-channel creation and notification work scheduling off the main thread during
  startup.
- Automatic "Recommended" refreshes now wait for Wi-Fi / an unmetered connection. Pull-to-refresh
  still works on mobile data.

## [build-16]

### Fixed
- Installer visibility on Android 11+: the package-visibility `<queries>` declaration now includes
  the `content` scheme and APK MIME type, so Android's package installer is reliably found for the
  in-app update handoff. `launchInstall` no longer depends on `resolveActivity()` returning non-null.
- Re-check that an update APK is inside the app's update cache and still has the installed app's
  signing certificate immediately before launching the Android install prompt, since the file path
  reaches `MainActivity` through an intent.
- Handled Android 15's `onTimeout(startId, fgsType)` foreground-service timeout callback for the
  `dataSync` update download service.
- Deduplicated the queue-button and chapter-name 100 ms player callbacks using stable runnables and
  tokens, so returning to the player can no longer stack 2–3 parallel polling loops.

## [build-15]

### Fixed
- In-app update install handoff: setting the intent's MIME type after its data URI cleared the URI
  (Android's `Intent.setType()` resets `mData`), so the installer never received the APK. Now both
  are set together with `setDataAndType()`.
- If no Android installer is available, the GitHub release page is opened only once instead of
  repeating every time you return to the app.

## [build-14]

### In-app updates
- **Update dialog with release notes** — tapping **Check for update** now shows the build title and
  changelog, with **Download & install** and an **Open on GitHub** fallback.
- **In-app APK download with progress** — a foreground service downloads the signed APK with a
  progress notification, **Cancel**, and **Retry**, so it keeps working if you switch apps.
- **Verified before install** — every download is checked against the GitHub asset size and
  SHA-256 digest, and its signing certificate must match the installed app before Android's
  install prompt is shown. Only URLs of this fork's GitHub releases are ever downloaded.
- **Standard install confirmation** — tapping **Update ready to install** opens Android's normal
  Install/Update prompt, with a guided **Install unknown apps** settings step if needed. Silent
  installation is not possible for a sideloaded app.
- **Updater reliability** — fixed cancellation races and false failure notifications, background
  retry, repeated install prompts after activity recreation, and stale permission dialogs; old
  update APKs are cleaned from cache and Android 15 foreground-service timeouts are handled.

### Battery and performance
- Stopped two self-rescheduling 100 ms player loops (queue buttons and chapter name) from running
  while the player view is hidden or detached, which previously kept the activity in memory and
  woke the CPU in the background.
- SponsorBlock segment checks now reschedule immediately after a seek or playback speed change, so
  fast playback doesn't skip past short segments between checks.
- Cleared stale segment bounds when switching videos, shortened the in-segment check interval, and
  reset cached audio-player time labels when the view is recreated.
- Fixed negative "time left" text for live streams or videos with unknown duration.

### Previous fork improvements
- Monthly automatic update checks, battery-aware background work, home recommendations caching
  (excluded from backups), and automatic retry on playback source errors.

## [build-13]

- Added the in-app update download and install flow with SHA-256 and signing-certificate checks,
  release notes dialog, progress notification, and Android install handoff.
- Unit tests for the fork's update decision logic and release asset/digest verification.

## [build-12]

- Build workflow injects the fork repository, build number, and enabled update checks into the app,
  and verifies the signing certificate before publishing.
- Monthly automatic update checks and reduced CPU/battery use in background playback and feed work.
