# Releases & Signing

Releases are built and signed by GitHub Actions from `v*` git tags and published with `CHANGELOG.md` notes.

## Keystore & Local Signing

The release keystore is **never** committed to the repository:

- **Keystore path:** `~/.config/omadesk/release.jks` (PKCS12, alias `release`)
- **Local Gradle properties (`~/.gradle/gradle.properties`, mode `600`):**
  - `omadeskReleaseStoreFile=/home/<user>/.config/omadesk/release.jks`
  - `omadeskReleaseStorePassword=...`
  - `omadeskReleaseKeyAlias=release`
  - `omadeskReleaseKeyPassword=...`

`app/build.gradle.kts` keeps one `applicationId` (`dev.omadesk`) for both `debug` and `release` and signs both with the release key when configured, so local dev APKs install cleanly over release APKs (and vice versa). If the properties are missing, builds fall back to the debug key with a warning.

## Tag-Derived Versioning

`app/build.gradle.kts` computes `versionName` and `versionCode` from git tags (never hardcode them):

- Tag `v0.1.0` (`-PappVersionName=0.1.0`): `versionCode = 10000` (`major*1_000_000 + minor*10_000 + patch*100`)
- CI build after tag: `0.1.0-ci.N` (`+ 1 + N.coerceIn(0, 97)`)
- Local dev build: `0.1.0-dev` (`+ 99`)

## GitHub Actions & Secrets

- **CI (`.github/workflows/ci.yml`):** runs `:app:testDebugUnitTest` and `:app:assembleRelease` on pushes to `main` and pull requests.
- **Release (`.github/workflows/release.yml`):** triggers on `v*` tags (or manual `workflow_dispatch`), requires `RELEASE_KEYSTORE_BASE64`, runs `:app:testDebugUnitTest`, builds signed `omadesk-<version>.apk` + `.sha256`, extracts `## [<version>]` from `CHANGELOG.md`, and creates the GitHub Release.
- **Required repo secrets:** `RELEASE_KEYSTORE_BASE64` (`base64 -i ~/.config/omadesk/release.jks`), `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` (`release`), `RELEASE_KEY_PASSWORD`.

## Cutting a Release

Run `scripts/release.sh` from a clean `main` branch:

```bash
scripts/release.sh 0.2.0 --dry-run   # validate tests, tag, and CHANGELOG.md promotion
scripts/release.sh 0.2.0 --push      # promote ## [Unreleased] -> ## [0.2.0], commit, tag v0.2.0, push
```

`scripts/release.sh` runs `:app:testDebugUnitTest`, promotes `## [Unreleased]` in `CHANGELOG.md`, updates compare links for `https://github.com/towgenik/omadesk`, commits `release: vX.Y.Z`, and creates annotated tag `vX.Y.Z`.


## Native / bundled library notes (2026-12-24)

- Releases default to `arm64-v8a` only and contain no native Wallpaper Engine scene library (`libapolline_android.so`, `app/src/main/jniLibs/`, `third_party/apolline-*` and `scripts/build-apolline-android.sh` were removed). Only the transitive native libs from AAR dependencies remain, including `libzstd-jni-1.5.7-4.so` (zstd AAR), `libconscrypt_jni.so`, `libspake2.so` and `libandroidx.graphics.path.so`, plus pinned MIT JavaSteam jars in `app/libs/` (pinned commit `433f2ad...`). Kotlin/Compose plugin is 2.2.20 (JavaSteam metadata requirement).
- Before tagging, unzip the release APK to confirm only `lib/arm64-v8a/` exists, no `libapolline_android.so`/assets-folder/WebView leftovers are present, run `zipalign -c -P 16 4`, and confirm `assets/third_party_notices.txt` is present (and contains no dead Apolline/Rust-crate sections). Keep `THIRD_PARTY_NOTICES.md`/`third_party/` notices current. Never add Wallpaper Engine assets or Workshop content to the repo/APK.
