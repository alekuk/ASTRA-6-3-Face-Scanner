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

## Voice conversation
The «Голос» button starts a real-time spoken conversation using the Gemini Live API. You can interrupt the answer by speaking. The app picks a voice-capable model from the list available to your key. While the screen is open, microphone audio is streamed to Google; it stops when you leave the screen.

## Important limitation
This is a face-signal demo, **not a lie detector**. Facial movements and smile/eye probabilities cannot reliably establish whether a person is lying. No camera frames are saved or uploaded by this app.
