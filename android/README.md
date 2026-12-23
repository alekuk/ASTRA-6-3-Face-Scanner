# ASTRA 6.3 Face Scanner (Android starter)

Starter project: live full-screen camera preview and on-device face detection using CameraX + ML Kit.

## Build
1. Install Android Studio (recent stable) and Android SDK 35.
2. Open this folder as a project.
3. Allow Gradle sync to download dependencies.
4. Run on an Android phone and grant camera permission.

## Included
- Full-screen camera preview with a button to switch between the front and back cameras.
- Face detection and ML Kit smile/eye-open probability signals.
- Dark sci-fi styled basic UI.

## ASTRA AI (Gemini agent)
The button «Чат с ASTRA AI» opens a chat that calls the Gemini API directly from the phone. Get a key at https://aistudio.google.com/apikey and paste it into the chat's «Настройки». No server is needed. The key is kept in the app's private storage and is not part of the APK or the repository.

Chat messages are sent to Google Gemini. Scan values (smile / eye-open percentages, no images) are sent only when the checkbox in the chat is turned on; it is off by default.

## Live AI on the camera screen
The «ИИ: старт» button starts a real-time voice conversation (Gemini Live API) over the camera view. The assistant receives one camera frame per second, comments on what it sees after 3 quiet seconds (can be turned off), answers spoken questions, and is instructed to speak Russian with a Caucasian accent. While it is on, camera frames and microphone audio are streamed to Google; it stops when you press «ИИ: стоп» or leave the screen.

## Memory and opening apps
Names and facts the user tells the assistant are kept permanently (up to 200). Chat and voice also share a history of the last 400 messages, stored in the app's private storage and sent to Gemini as context. «Очистить память» in the chat deletes it; uninstalling the app does too.

Ask the assistant to open an installed app by name. If the name is not found, the list of installed app names is sent to Gemini so it can pick one. The live conversation keeps running in the background with a notification (and a «Остановить» button); the camera is only used while the app is on screen. Opening screens from the background needs the «display over other apps» permission.

Phone commands: YouTube/web/maps search, websites, dialer (the user presses call), timer, alarm, volume, media play/pause/next, home screen. 

Inside other apps the assistant can read the screen, tap, type, scroll and go back once «ASTRA: управление приложениями» is enabled in Android accessibility settings. Screen text is sent to Gemini; password fields are skipped. Buttons that look like send/pay/delete/install require confirmation. In a voice conversation, sending a message or placing a call is confirmed by saying «да» (checked by the app against the speech transcript, not by the model), and the live AI switches off when a call starts; payments, deletion and installs, and everything in the text chat, still need a tap on screen. Also, and system settings and installers are blocked. The check relies on button labels and ids, so an unlabeled button may not be recognised.

## Signing
APKs in [`../apk`](../apk) are re-signed after the CI build with one permanent key, so new versions install over old ones. The key is kept in the untracked `signing/` folder of the workspace; never commit it. APKs downloaded from the Actions tab use a temporary debug key and cannot update them. CI can also use the key itself if a `SIGNING_KEY` repository secret (`password:base64-of-PKCS12`, alias `astra`) is ever added.

## Battery
Face detection runs on every frame. The live AI switches itself off after 1 minute without speech from the user.

## Recognising people
«Запомнить лицо» enrols a person (with their consent) from a few camera frames; «Мои лица» lists and deletes them. Matching runs on the phone with the OpenCV Zoo SFace model (Apache-2.0, downloaded and checksum-verified in CI; for a local build put it at `app/src/main/assets/sface.onnx`). Only numeric face templates are stored, no photos. People who were not enrolled are not identified. While the live AI is on, the recognised name is sent to Gemini. Recognition can be wrong, do not use it for anything security-related; a photo of a person can fool it.

## Call test
«Тест звонка» checks whether talking on a call through the speakerphone is possible on a particular phone: it speaks three test phrases with different audio attributes and measures whether the microphone returns sound during the call. Nothing is stored or sent. Android does not let ordinary apps read or write the call audio directly.

## Wake phrase
«Салам: вкл» keeps a foreground service listening for «салам алейкум» and opens the app with the live AI. Recognition runs offline with Vosk (`vosk-model-small-ru-0.22`, Apache-2.0), downloaded once on the phone and checksum-verified. It needs «display over other apps», does nothing while the phone is locked, and has to be resumed by opening the app once after a reboot.

## Important limitation
This is a face-signal demo, **not a lie detector**. Facial movements and smile/eye probabilities cannot reliably establish whether a person is lying. No camera frames are saved; they are uploaded only while the live AI is on.
