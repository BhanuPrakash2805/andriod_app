# Build and install

## Requirements

* JDK 17 (Temurin 17 was used for the verified build).
* Android SDK with platform 35 and build-tools 35.0.0 (platform-tools optional, for `adb`).
  Set `ANDROID_HOME` to the SDK folder, or create `local.properties` with
  `sdk.dir=C\:\\path\\to\\sdk`.
* Internet access on the first build (Gradle wrapper 8.11.1 and dependencies download).

## Commands

```sh
# unit tests
./gradlew testDebugUnitTest

# debug APK
./gradlew assembleDebug
# -> app/build/outputs/apk/debug/app-debug.apk

# release APK (signed with the debug key unless signing env vars are set)
./gradlew assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

Optional release signing (environment variables):

```sh
export SIGNING_KEYSTORE_PATH=/path/to/release.jks
export SIGNING_STORE_PASSWORD=...
export SIGNING_KEY_ALIAS=...
export SIGNING_KEY_PASSWORD=...
```

Create a keystore once with:

```sh
keytool -genkeypair -v -keystore release.jks -alias aura -keyalg RSA -keysize 4096 -validity 10000
```

## Install on a phone

1. Copy the APK to the phone (USB, cloud drive or `adb install -r app-debug.apk`).
2. Tap the APK. Allow installs from the file manager when Android asks.
3. On Android 13+ the accessibility switch may be greyed out:
   Settings → Apps → Aura AI → ⋮ → **Allow restricted settings**, then enable Accessibility.

## Test suite

```sh
./gradlew testDebugUnitTest
```

Reports: `app/build/reports/tests/testDebugUnitTest/index.html`.

The provider tests use OkHttp MockWebServer on localhost. No API key, no internet and no
paid credits are needed.

## Continuous integration

`.github/workflows/build-apk.yml` was **not** copied. If you push this project to GitHub and
want CI, write a workflow that runs `./gradlew testDebugUnitTest assembleDebug` with JDK 17.
