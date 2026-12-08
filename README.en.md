# Vector Broadcast Guard

[日本語](README.md) · [English](README.en.md)

A libxposed module that cleans up stale Android broadcast receiver registrations left behind when an official Vector receiver disconnects. This prevents exceptions in the Android system process when broadcasts are delivered to disconnected receivers during app installs or updates.

When an ADB incremental install makes a module APK invisible to Vector's daemon, Vector Broadcast Guard uses root to mirror the APK into Vector's mount namespace without modifying Vector itself. A system-side package watcher notifies the module on app updates, cleans up mirrors on normal full updates, keeps mirrors across soft reboots when the daemon remains alive, verifies mirrored files against the original APK, and removes mirrors on complete uninstall.

## Compatibility

- Android 17 (API 37) or later
- Official Vector (libxposed API 102)

No hardcoded device model or single-build restrictions apply. Per-feature DexKit resolution with persistent caching verifies target method structures before enabling each hook, re-analyzing only after OS or firmware updates so normal startups stay lightweight. Whether an individual module hot reloads immediately after an update also depends on that module.

## Installation

1. Install the signed APK from Releases.
2. Enable **Vector Broadcast Guard** in Vector and scope it to the system framework (`system`).
3. Perform a soft reboot so the system framework loads the module.
4. Grant root permission to **Vector Broadcast Guard** in KernelSU (required to mirror incremental APKs).

## Build

Run `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` to run tests, lint, and build an unsigned release APK. `tools/build-release.sh` builds a signed APK using your local signing key.
