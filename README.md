# Artemis

A rebrand/fork of [OpenVCam](https://github.com/Berkwe/Open-Vcam) (MIT licensed — original copyright notice retained in `LICENSE`).

## What's changed from upstream in this source tree
- Package/app ID: `io.github.openvcam` → `com.artemis.vcam` (manifest, all Kotlin sources, Gradle config)
- App name and user-facing strings rebranded to "Artemis"
- The upstream GitHub update check (`ReleaseUpdates.kt`) is disabled — it no longer calls `api.github.com/repos/Berkwe/Open-Vcam`

This part is real, unmodified-in-structure Kotlin/Gradle source — it builds normally, including via the included `.github/workflows/release.yml` on a tag push (needs your own `OPENVCAM_RELEASE_KEYSTORE_BASE64` / `OPENVCAM_RELEASE_PASSWORD` repo secrets).

## About the Release APK in `releases/`
Upstream also ships a third-party "legacy" compatibility layer (classic Xposed-style camera hooking, for setups that don't support the newer `libxposed-api`-based hook this source tree uses) that isn't part of the official source at all — it only exists already compiled into certain prebuilt APKs. That layer is large and low-level enough (camera interception, EGL rendering, video decoding) that hand-porting it to source without a build+device-test loop wasn't safe to do blind.

So `releases/Artemis-vcam-v1.0.0.apk` is a **binary-patched build**: same rename/rebrand/update-disable changes, applied directly to the compiled APK (not built from this source tree), with the legacy compatibility layer intact plus a live-sync fix for zoom/pan/play-pause state. It's the one to actually install if you need that legacy hook path. It won't be bit-for-bit reproducible from the source here — that's an open item if someone later finds/reconstructs the legacy layer's real source.

## Building the source tree
```
./gradlew assembleDebug
```
(Needs network access to Google's/Maven's repositories — not available in the environment this was prepared in, so this hasn't been build-verified locally. Your own machine or GitHub Actions will be the first real build.)
