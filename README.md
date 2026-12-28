# Gallery

Gallery is a personal, local-first Android media gallery.

## Current implementation

- Two primary sections: all photos and albums.
- Media timeline grouped by capture date and source folder.
- Capture-time priority: EXIF DateTimeOriginal, MediaStore DATE_TAKEN, then DATE_MODIFIED.
- Image, GIF and video thumbnails, with in-app video playback.
- Album search, pinning, aliases, custom covers, sorting and layout preferences.
- Multi-selection, sharing, folder moves and Android system trash integration.
- Local settings stored with DataStore; album metadata stored with Room.
- MediaStore change observation and foreground refresh.
- No account, cloud upload, advertising, analytics SDK, root requirement or broad storage permission.

## Build and validation

The GitHub Actions workflow runs Android Lint and Kotlin compilation on pushes to `main`.

A debug APK is generated only when the workflow is manually dispatched with `build_apk=true`. The resulting artifact is named `gallery-debug-apk`.

Open **Actions → Build Gallery APK → Run workflow**, select the `main` branch, enable `build_apk`, then download the artifact from the completed run.

## Important validation note

A successful CI build verifies static analysis and compilation (and APK packaging when manually requested); it does not replace installation and behavior testing on a physical device. Android version-specific MediaStore authorization, trash/restore behavior, folder operations, large batch moves and timeline gestures still require device validation.
