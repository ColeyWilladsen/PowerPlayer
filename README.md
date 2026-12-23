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

The app targets API 36 and requires Android 8.0 (API 26) or newer. Open
PowerPlayer on the phone and grant audio access before browsing local music.

## Android Auto and playback architecture

- `PlaybackService` owns ExoPlayer and exposes a Media3 `MediaLibrarySession`.
- ExoPlayer handles media audio focus, music audio attributes, headset
  disconnection, and a player-managed local wake mode for screen-off playback.
  Android's audio system handles Bluetooth, wired, and Android Auto routing;
  Media3's session service manages the playback notification and foreground
  service lifecycle.
- Android Auto browses the service's root, songs, and folder hierarchy using
  standard media-browser APIs; there are no custom Android Auto screens.
- `FolderScanner` reads audio metadata and content URIs from MediaStore.
- `PlaylistManager` creates browseable and playable Media3 items.
- `VoiceSearchHandler` matches spoken/search queries against track metadata.
- `SettingsRepository` stores the last track and position for playback
  resumption.
- `MainActivity` requests the runtime audio permission and does not own playback.

The media session service declares the Media3 and legacy browser service actions,
and the required media-playback foreground-service permissions so playback can
continue with the screen locked or the activity stopped.

Android Auto media discovery is declared with the `com.google.android.gms.car.application`
metadata and `res/xml/automotive_app_desc.xml`. Service connections return
immediately using Media3's controller trust defaults: trusted media controllers
receive playback controls, and untrusted browsers retain read-only library access
instead of being denied.
The media-play-from-search action is also registered and resolves voice queries
through the local music library.
