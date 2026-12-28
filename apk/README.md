# Aura AI APK downloads

## File

- `aura-ai-2.0.0-arm64-debug.apk` — debug build, version 2.0.0 (versionCode 200).
- Size: 84,320,014 bytes (about 80 MB).
- CPU: arm64-v8a only (most current phones). It does not run on x86 emulators.
- Signature: Android debug key.

## Install on the phone

1. Open this file on the phone and download it.
2. Allow "Install unknown apps" for your browser.
3. Open the APK and tap Install.
4. If an older Aura AI build is installed, it must use the same debug key.
   Otherwise uninstall the old app first.

By USB (optional):

```
adb install -r apk/aura-ai-2.0.0-arm64-debug.apk
```

## Limits

- This is a debug build, not a release build.
- Offline speech models are not inside the APK. Offline speech needs the
  model folders `te-en` and `en-in` in the app files folder
  (`/data/user/0/com.aura.ai/files/speech-models/`).
  Without them, the app shows an honest "model missing" message.
- Cloud speech needs the user's own API key and the cloud speech setting on.

## Build it again

```
JAVA_HOME=.toolchain/jdk-17.0.21.1+2 ANDROID_HOME=.toolchain/sdk \
  ./gradlew assembleDebug -PabiOnly=arm64-v8a
```

Without `-PabiOnly=arm64-v8a` the build makes one universal APK with all four
CPU types. That file is about 247 MB and is too large for GitHub, so it is not
committed.
