# ASTRA 6.3 Face Scanner (Android starter)

Starter project: live front-camera preview, on-device face detection using CameraX + ML Kit, and OpenAI's **GPT-6.3 Astra** (`gpt-6.3-astra`) saying out loud, in Russian with a Caucasian accent, what it sees.

## Get the APK from GitHub
Every push builds a debug APK.

1. Open the repository's **Actions** tab and pick the newest successful **Android build** run.
2. Under **Artifacts**, download `astra-face-scanner-debug.apk` (you need to be signed in to GitHub).
3. Open the file on an Android 6.0+ phone, allow installation from that source, then grant camera permission.

This is a debug build for testing, not for store release. Each CI run signs it with a new debug key, so uninstall the old copy before installing a newer one (you then have to connect Astra again).

## Spoken commentary
While the camera is open, Astra looks at a frame, says one or two short sentences about what it sees, pauses, and looks again, roughly every 15 seconds. The app asks before turning this on the first time.

- **▶ Комментируй / ⏹ Замолчи** turns it on and off. Your choice is remembered.
- **Один раз** gives a single, longer description of one frame.
- It stops after 10 minutes, after a permanent error such as a used-up limit, or after three failures in a row. It never runs while the app is in the background.
- Every remark costs one Astra request: it counts against your ChatGPT plan limit, or is billed to your API key.

### The voice

| Voice | Needs | The accent |
| --- | --- | --- |
| Phone (Android text-to-speech) | A Russian voice installed on the phone. Free. | An imitation: Astra spells the accent into the words («слюшай», «харашо») and the phone reads them. |
| OpenAI (`gpt-audio-1.5`) | An API key. Billed per use. | The voice model is asked to speak with the accent. |

The OpenAI voice is used whenever an API key is saved; **Настройки** switches back to the phone's voice. A ChatGPT plan cannot pay for OpenAI's voice, because plan usage is text only. Voices are AI-generated. If the OpenAI voice fails, the app says why and carries on with the phone's voice.

## Connect Astra
Connect one of two ways:

- **Continue with ChatGPT** (main screen). Uses the limit of your own ChatGPT plan through [Sign in with ChatGPT for open-source apps](https://developers.openai.com/siwc/token-sharing-open-source). Astra needs Plus, Pro or Business. Approve the sign-in and plan usage in the browser, then go back to the app. Manage the app's limit at <https://chatgpt.com/settings/usage>.
- **API key** (**Настройки → Ввести API-ключ**). Billed at [platform.openai.com](https://platform.openai.com), separately from a ChatGPT subscription.

No key or token is built into the app or stored in this repository. What you connect stays on the phone, encrypted with an Android Keystore key, and is excluded from backups.

**Privacy.** Frames are sent to OpenAI only while the commentator is on (the screen says so) or when you press **Один раз**, and only after you agreed. With the OpenAI voice, the text of each remark is also sent to be spoken. The app does not save frames or audio and asks OpenAI not to store the responses (`store: false`); OpenAI's data policies still apply. Astra is instructed to describe only what is visible, not to identify people and not to judge honesty, health, age, gender, ethnicity or character. Point the camera only at people who agreed to it.

## Build locally
1. Install Android Studio (recent stable) and Android SDK 35.
2. Open this folder as a project and let Gradle sync.
3. Run on an Android phone, or build from a terminal with `./gradlew assembleDebug` (JDK 17). The APK is written to `app/build/outputs/apk/debug/`.
4. Run the tests with `./gradlew testDebugUnitTest`. They check sign-in, token refresh, the Astra and voice requests against a local fake server, and the commentary loop, without an OpenAI account.

## Included
- Camera permission and front-camera preview.
- Face detection and ML Kit smile/eye-open probability signals.
- Spoken commentary and single descriptions by GPT-6.3 Astra, with ChatGPT sign-in or an API key.
- Dark sci-fi styled basic UI (on-screen text is mostly Russian).

## Important limitation
This is a face-signal demo, **not a lie detector**. Facial movements and smile/eye probabilities cannot reliably establish whether a person is lying, and neither can Astra. Live face detection stays on the phone; frames leave it only as described under Privacy.
