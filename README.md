# PowerPlayer

PowerPlayer is a native Kotlin music player whose playback and media library are
hosted by AndroidX Media3 `MediaLibraryService`. Android Auto and other media
controllers can browse and play the library while the phone UI is not visible.

## Requirements

- JDK 17 or newer
- Android SDK platform 36 (API 36)
- Gradle wrapper (included)

The project uses Android Gradle Plugin 9.4.1, Kotlin Gradle Plugin 2.5.0, and
AndroidX Media3 1.11.2.

## Build

On Windows:

```powershell
.\gradlew.bat :app:assembleDebug
```

Install on a connected Android device:

```powershell
.\gradlew.bat :app:installDebug
```

The app targets API 36 and requires Android 8.0 (API 26) or newer. On first
launch, choose **Select Music Folder** and select the root folder using the
system folder picker. PowerPlayer persists the SAF read grant and selected URI;
the selection is reused after restarts. No broad storage permission is required.

## Android Auto and playback architecture

- `PlaybackService` owns ExoPlayer and exposes a Media3 `MediaLibrarySession`.
- ExoPlayer handles media audio focus, music audio attributes, headset
  disconnection, and a player-managed local wake mode for screen-off playback.
  Android's audio system handles Bluetooth, wired, and Android Auto routing;
  Media3's session service manages the playback notification and foreground
  service lifecycle. Platform audio focus handles calls and temporary
  navigation interruptions; noisy-route handling pauses when a Bluetooth or
  wired output disconnects.
- Android Auto browses a standard `Folders` category and indexed folder
  hierarchy through MediaLibrarySession callbacks; folders are both browsable
  and playable, with no custom Android Auto screens.
- `MainActivity` provides folder selection, rescanning, and phone-side folder
  playback controls. Folder playback is sent through the MediaLibrarySession.
  Selection uses `ACTION_OPEN_DOCUMENT_TREE`; access is retained with a
  persistable SAF grant, not broad filesystem permissions.
- `FolderScanner` recursively enumerates the selected document tree on an IO
  dispatcher and indexes MP3/FLAC files, empty folders, metadata, and artwork.
- `MusicLibraryRepository` owns an application-scoped scan coroutine and
  persists the folder/file catalog in Room. Complete scans are committed in a
  transaction; a failed or cancelled scan leaves the previous catalog intact.
  Rescans reuse metadata for unchanged files.
- The Room catalog stores stable document-URI-derived IDs and supports folder
  name lookup, descendant traversal, and recursive audio retrieval for the
  service's browse and search requests.
- `PlaylistManager` builds temporary in-memory playlists for a selected folder,
  including descendants in alphabetical folder order and tracks ordered by
  embedded track number then filename. It filters scan-marked unreadable files
  and never creates physical playlist files.
- Playing a folder replaces ExoPlayer's queue with that fixed playlist snapshot;
  later library scans do not mutate a queue already in progress. ExoPlayer
  provides shuffle/repeat controls, and playback errors advance past failed
  tracks. The service-owned queue survives ordinary Activity recreation.
- Playback state checkpoints the active folder, ordered track IDs, current
  track/position, shuffle, and repeat settings. After process recreation the
  service restores a paused queue without starting audio; Android Auto can
  reconnect to the library and request playback resumption. Position is saved
  during playback at 30-second intervals and on player state changes.
- `VoiceSearchHandler` normalizes media-search queries, prioritizes exact and
  unique folder-name matches over track metadata, and resolves duplicate folder
  names deterministically.
- `SettingsRepository` stores the selected root folder and playback recovery
  state. Service startup refreshes the persisted library asynchronously and
  reports revoked permissions, scan issues, missing tracks, and decoder errors
  to the local `PowerPlayerPlayback` log.

The media session service declares the Media3 and legacy browser service actions,
and the required media-playback foreground-service permissions so playback can
continue with the screen locked or the activity stopped. Reconnecting Android
Auto does not itself issue a play command; the restored queue remains paused
until the user or media controller requests playback. The app relies on Android
for audio routing and focus changes rather than tracking car or Bluetooth
connections with custom polling.

Android Auto media discovery is declared with the `com.google.android.gms.car.application`
metadata and `res/xml/automotive_app_desc.xml`. Service connections return
immediately using Media3's controller trust defaults: trusted media controllers
receive playback controls, and untrusted browsers retain read-only library access
instead of being denied.
The media-play-from-search action is also registered and resolves voice queries
through the local music library. Folder names take priority over metadata
matches; duplicate folder names resolve deterministically by relative path and
stable folder ID. An empty playback search resumes the last saved queue and
position.

### Voice-search diagnostics and device acceptance

The app handles media-session search requests and the legacy
`MEDIA_PLAY_FROM_SEARCH` service action, but Google Assistant/Gemini decides
whether a spoken request is routed to PowerPlayer; the app cannot register or
guarantee arbitrary phrases. Inspect local device logs with:

```powershell
adb logcat -s PowerPlayerPlayback
```

Relevant events identify a request received, folder match, generated playlist,
playback start, or playback failure. If no request-received event appears, the
assistant may not have routed the request to PowerPlayer. Successful host
builds and unit tests do not verify real voice routing or playback in a Honda
CR-V; that requires repeated in-vehicle Android Auto tests.

## Library tests

Run the catalog scanner and Room repository tests on the host:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests com.powerplayer.android.FolderScannerTest --tests com.powerplayer.android.library.MusicLibraryRepositoryTest
```

The test suite includes a synthetic 10,000-track, 561-folder fixture and prints
scan, lookup, retrieval, database-size, and approximate-memory measurements.
