# ASTRA 6.3 Face Scanner (Android starter)

Starter project: live front-camera preview and on-device face detection using CameraX + ML Kit.

## Get the APK from GitHub
Every push builds a debug APK.

1. Open the repository's **Actions** tab and pick the newest successful **Android build** run.
2. Under **Artifacts**, download `astra-face-scanner-debug.apk` (you need to be signed in to GitHub).
3. Open the file on an Android 6.0+ phone, allow installation from that source, then grant camera permission.

This is a debug build for testing, not for store release. Each CI run signs it with a new debug key, so uninstall the old copy before installing a newer one.

## Build locally
1. Install Android Studio (recent stable) and Android SDK 35.
2. Open this folder as a project and let Gradle sync.
3. Run on an Android phone, or build from a terminal with `./gradlew assembleDebug` (JDK 17). The APK is written to `app/build/outputs/apk/debug/`.

## Included
- Camera permission and front-camera preview.
- Face detection and ML Kit smile/eye-open probability signals.
- Dark sci-fi styled basic UI (on-screen text is in Russian).

## Important limitation
This is a face-signal demo, **not a lie detector**. Facial movements and smile/eye probabilities cannot reliably establish whether a person is lying. No frames are intentionally saved or uploaded by this starter app.
