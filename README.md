# ASTRA 6.3 Face Scanner (Android starter)

Starter project: live front-camera preview, on-device face detection using CameraX + ML Kit, and an on-demand description of a snapshot by OpenAI's **GPT-6.3 Astra** (`gpt-6.3-astra`).

## Get the APK from GitHub
Every push builds a debug APK.

1. Open the repository's **Actions** tab and pick the newest successful **Android build** run.
2. Under **Artifacts**, download `astra-face-scanner-debug.apk` (you need to be signed in to GitHub).
3. Open the file on an Android 6.0+ phone, allow installation from that source, then grant camera permission.

This is a debug build for testing, not for store release. Each CI run signs it with a new debug key, so uninstall the old copy before installing a newer one (you then have to connect Astra again).

## Ask GPT-6.3 Astra
**Спросить Astra** takes one front-camera frame and shows Astra's short description, in Russian, of what is visible: facial expression, eyes, head position, lighting and picture quality. Connect one of two ways:

- **Continue with ChatGPT** (main screen). Uses the limit of your own ChatGPT plan through [Sign in with ChatGPT for open-source apps](https://developers.openai.com/siwc/token-sharing-open-source). Astra needs Plus, Pro or Business. Approve the sign-in and plan usage in the browser, then go back to the app. Manage the app's limit at <https://chatgpt.com/settings/usage>.
- **API key** (**Настройки → Ввести API-ключ**). Billed at [platform.openai.com](https://platform.openai.com), separately from a ChatGPT subscription.

No key or token is built into the app or stored in this repository. What you connect stays on the phone, encrypted with an Android Keystore key, and is excluded from backups.

**Privacy.** A frame leaves the phone only when you press the button, after a one-time confirmation. The app does not save it and asks OpenAI not to store the response (`store: false`); OpenAI's data policies still apply. Astra is instructed not to identify people and not to judge honesty, health, age, ethnicity or character.

## Build locally
1. Install Android Studio (recent stable) and Android SDK 35.
2. Open this folder as a project and let Gradle sync.
3. Run on an Android phone, or build from a terminal with `./gradlew assembleDebug` (JDK 17). The APK is written to `app/build/outputs/apk/debug/`.
4. Run the tests with `./gradlew testDebugUnitTest`. They check sign-in, token refresh and the Astra request against a local fake server, without an OpenAI account.

## Included
- Camera permission and front-camera preview.
- Face detection and ML Kit smile/eye-open probability signals.
- Snapshot description by GPT-6.3 Astra, with ChatGPT sign-in or an API key.
- Dark sci-fi styled basic UI (on-screen text is mostly Russian).

## Important limitation
This is a face-signal demo, **not a lie detector**. Facial movements and smile/eye probabilities cannot reliably establish whether a person is lying, and neither can Astra. Live face detection stays on the phone; only a frame you send with the button leaves it.
