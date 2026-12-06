# Lite Recorder for Android

A lightweight Android screen-recording starter app intended for gameplay capture. It uses Android MediaProjection with MediaRecorder (H.264/MP4), a foreground service and MediaStore output in Movies/LiteRecorder.

## Options
- 720p / 30 FPS recommended as the low-load starting point
- 1080p / 30 FPS
- 720p / 60 FPS
- 1080p / 60 FPS (highest load)

## Limitations
- No screen recorder can guarantee zero gameplay lag. Recording consumes encoder, memory bandwidth, GPU/compositor and battery resources; results vary by phone, temperature and game settings.
- This initial build records screen video only. It does not record Free Fire internal audio or microphone audio.
- Minimum Android version: Android 10 (API 29).
- This is an untested starter build until the GitHub Actions build succeeds and it is tested on a physical phone.

## Build an APK
GitHub Actions automatically builds a debug APK when code is pushed to main/master. You can also open the **Actions** tab and run **Build Lite Recorder APK** manually.

When the workflow succeeds:
1. Open the successful workflow run.
2. Scroll to **Artifacts**.
3. Download **LiteRecorder-debug-apk**.
4. Extract the artifact ZIP and install `app-debug.apk` on your Android phone.

Start by testing 720p / 30 FPS. Only increase the quality if gameplay remains smooth.
