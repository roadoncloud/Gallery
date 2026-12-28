# Gallery

A lightweight, offline Android gallery app built with Kotlin and Jetpack Compose.

## Current features

- Reads images stored locally on the device through MediaStore.
- Displays a three-column photo grid.
- Shows the source folder name and total photo count.
- No account, cloud upload, analytics, or advertising.

## Build

GitHub Actions builds a debug APK on every push to `main`, and can also be started manually from the Actions tab.

The generated APK is published as the workflow artifact named `Gallery-debug-apk`.
