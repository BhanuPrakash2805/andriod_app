# Milo APK downloads

## File

- `milo-2.0.0-arm64-debug.apk` — debug build of the app, version 2.0.0 (versionCode 200).
- App name: Milo. The old name "Aura AI" is gone from the screens.
- CPU: arm64-v8a only (most current phones). It does not run on x86 emulators.
- Signature: Android debug key.

The Android package name stays `com.aura.ai`. This keeps the existing app data,
settings and saved API keys when you install this build over the old one.

## Install on the phone

1. Open this file on the phone and download it.
2. Allow "Install unknown apps" for your browser.
3. Open the APK and tap Install.

By USB (optional):

```
adb install -r apk/milo-2.0.0-arm64-debug.apk
```

## Limits

- This is a debug build, not a release build.
- Offline speech models are not inside the APK. Offline speech needs the
  model folders `te-en` and `en-in` in the app files folder
  (`/data/user/0/com.aura.ai/files/speech-models/`).
  Without them, the app shows an honest "model missing" message.
- Cloud speech needs the user's own API key and the cloud speech setting on.
- The wake word is now "Hey Milo". Enrolled voice samples were recorded with
  the old words, so enroll your voice again after this update.

## Build it again

```
JAVA_HOME=.toolchain/jdk-17.0.21.1+2 ANDROID_HOME=.toolchain/sdk \
  ./gradlew assembleDebug -PabiOnly=arm64-v8a
```

Without `-PabiOnly=arm64-v8a` the build makes one universal APK with all four
CPU types. That file is about 247 MB and is too large for GitHub, so it is not
committed.
