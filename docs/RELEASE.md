# Release and CI

This page explains how APKs are built by GitHub Actions and how to publish a
signed release.

## 1. Normal builds (no secrets needed)

Workflow: `.github/workflows/android-build.yml`

- Runs on every push to `main`.
- Runs by hand from **Actions > Android Build > Run workflow**.
- Steps: JDK 17 (Temurin), Android SDK, unit tests, debug APK, release APK.
- Artifacts on the run page:
  - `aura-ai-apks-<run>`: APK files and `SHA256SUMS.txt`.
  - `build-logs-<run>`: Gradle logs and test reports. These are uploaded also
    when the build fails.

Signing state in this workflow:

- If the four signing secrets below are **not** set, Gradle signs the release
  APK with the debug key. The file is then named
  `aura-ai-release-DEBUG-KEY-not-for-production.apk`, and the workflow adds a
  warning. Use it for testing only.
- If all four secrets are set, the release APK is signed with the release key
  and named `aura-ai-release-signed.apk`. The workflow fails if that APK turns
  out to be debug-signed.

Artifacts need a GitHub login to download and are deleted after 30 days.

## 2. Published GitHub Release (signed)

Workflow: `.github/workflows/android-release.yml`

- Runs on a tag push like `v2.0.1`, or by hand with an existing tag name.
- Needs the four repository secrets. **If any secret is missing, the workflow
  stops with an error before it builds or publishes anything.** A debug-signed
  APK is never published as a production release.
- After the build, it checks the APK certificate and fails if the signer is
  `CN=Android Debug`.
- It then creates a GitHub Release with:
  - `aura-ai-<tag>-release-signed.apk`
  - `aura-ai-<tag>-debug.apk`
  - `SHA256SUMS.txt`

Release downloads do not need a GitHub login (for a public repository).

## 3. Add signing secrets to GitHub

Secrets live in the repository, never in source code:
**Settings > Secrets and variables > Actions > New repository secret**.

The release keystore made on the build machine is `.toolchain/aura-release.jks`.
It is git-ignored and must stay private. Never commit it.

| Secret name | Value |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | Base64 text of `aura-release.jks` |
| `SIGNING_STORE_PASSWORD` | Keystore password |
| `SIGNING_KEY_ALIAS` | Key alias (local build uses `aura`) |
| `SIGNING_KEY_PASSWORD` | Key password |

Make the base64 text on Windows (PowerShell):

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\.toolchain\aura-release.jks")) | Set-Clipboard
```

Or in Git Bash:

```bash
base64 -w 0 .toolchain/aura-release.jks
```

Paste the result as `SIGNING_KEYSTORE_BASE64`. The workflow decodes it into a
temporary file and deletes it with the runner. Do not print secrets in build
logs; the workflows never echo them.

To see the certificate of the local release APK:

```bash
keytool -list -v -keystore .toolchain/aura-release.jks -alias aura
```

Keep a safe offline copy of the keystore and its passwords. If you lose them,
you cannot update the app on phones that already have it installed (the
signature must match).

## 4. Publish a release

```bash
git tag v2.0.1
git push origin v2.0.1
```

Then open **Actions > Android Release** and wait for the run to finish. The
release appears at:

`https://github.com/BhanuPrakash2805/andriod_app/releases`

## 5. Local build (same as before)

```bash
export JAVA_HOME="$PWD/.toolchain/jdk-17.0.21.1+2"
export ANDROID_HOME="$PWD/.toolchain/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$PATH"
export SIGNING_KEYSTORE_PATH="$PWD/.toolchain/aura-release.jks"
export SIGNING_STORE_PASSWORD="<your password>"
export SIGNING_KEY_ALIAS="aura"
export SIGNING_KEY_PASSWORD="<your password>"
./gradlew --no-daemon testDebugUnitTest assembleDebug assembleRelease
```

The local release APK stays at `app/build/outputs/apk/release/app-release.apk`.

## 6. Debug-signed pre-release (when signing secrets are missing)

If you do not want to add the signing secrets yet, you can still publish a test
build to GitHub Releases:

1. Create and push a tag: `git tag v2.0.0-debug-preview && git push origin v2.0.0-debug-preview`
2. Open **Actions > Android Release > Run workflow**.
3. Enter the tag name in `tag`.
4. Set `allow_debug_build` to `true`.

The run then publishes a **pre-release** with:
- title "Aura AI <tag> (DEBUG-SIGNED TEST BUILD)"
- file `aura-ai-<tag>-release-DEBUG-KEY-not-for-production.apk`
- file `aura-ai-<tag>-debug.apk`

Without `allow_debug_build`, the workflow stops with an error when the secrets
are missing. A debug-signed APK is never published as a normal (production)
release.

## 7. Test tags

A tag that ends with `-test` (for example `v2.0.1-test`) skips the secret check and
publishes a debug-signed pre-release automatically:

```bash
git tag v2.0.1-test
git push origin v2.0.1-test
```

The pre-release is clearly named "DEBUG-SIGNED TEST BUILD". Normal tags such as
`v2.0.1` still need the four signing secrets.

## 8. CI notes

- `settings.gradle.kts` lists Google's public Maven Central mirror first.
  GitHub Actions runners sometimes get `HTTP 429 Too Many Requests` from
  `repo.maven.apache.org`. Maven Central stays as a fallback.
- Never put passwords, keys or tokens in workflow files or logs. The workflows
  read them only from repository secrets and never echo them.
