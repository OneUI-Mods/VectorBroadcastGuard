# Vector Broadcast Guard

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/VectorBroadcastGuard/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/VectorBroadcastGuard/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases/latest)

[日本語](README.md) | **English** | [한국어](docs/README.ko.md) | [简体中文](docs/README.zh-CN.md) | [繁體中文](docs/README.zh-TW.md) | [Русский](docs/README.ru.md) | [Português (Brasil)](docs/README.pt-BR.md) | [Bahasa Indonesia](docs/README.id.md) | [Türkçe](docs/README.tr.md) | [Español](docs/README.es.md)

Vector Broadcast Guard is a headless libxposed module for official Vector. It has no launcher icon or app UI; it runs in the background to clean up stale broadcast receiver registrations and keep module APKs visible to the Vector daemon after ADB incremental installs. It leaves Vector itself unchanged.

## Features

- **Receiver cleanup** — When a Vector receiver disconnects, Guard removes its stale Android registration. This prevents exceptions in the system process when Android tries to deliver broadcasts to disconnected receivers during app installs or updates.
- **APK mirroring and verification** — A system-side watcher notifies Guard when apps are installed or updated. If an ADB incremental install makes a module APK invisible to the Vector daemon, Guard uses root access to mirror the APK into the daemon’s mount namespace and verifies the copy against the original.
- **Mirror retention and cleanup** — Guard keeps mirrors across soft reboots if the daemon stays alive. It removes obsolete copies on normal full updates and when a module is completely uninstalled.
- **Hot reload support** — Updates to Vector Broadcast Guard itself can safely reapply hooks through Vector’s hot reload.

Whether a module can hot reload immediately after an update also depends on the module itself.

## Requirements

- Android 17 (API 37) or later on `arm64-v8a` (`minSdk = 37`, `targetSdk = 37`)
- Official Vector (libxposed API 102)
- Scope set to the system framework (`system`)
- Root access is required to mirror APKs after incremental installs.

## Installation

1. Install the signed release APK from [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) or [Releases](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases).
2. Enable **Vector Broadcast Guard** in Vector’s module list and apply it to the system framework (`system`).
3. Perform a soft reboot so the system framework loads the module.
4. Grant root access to **Vector Broadcast Guard** in KernelSU or another root manager.

Because this module is headless, no settings app or launcher icon appears after installation.

## Supported languages

Vector Broadcast Guard is a headless module with no app UI, while its README documentation is available in **10 languages**:

- Japanese, English, Korean, Simplified Chinese, Traditional Chinese, Russian, Portuguese (Brazil), Indonesian, Turkish, and Spanish

Use the language switcher bar at the top of the page to read the documentation in your preferred language.

## Compatibility and bootloop protection

**Per-feature DexKit analysis** — Guard checks the structure of the target methods for each feature and enables only features that pass these checks. There are no restrictions tied to a specific device model or build. Normal startups reuse a persistent cache. Guard repeats the analysis only when the cache becomes invalid, such as after an OS, firmware, or module update.

**Bootloop protection** — `SystemServerCrashGuard` persists the startup state of `system_server` and marks it healthy 50 seconds after startup. If it exits before that point three times in a row and each restart occurs within 600 seconds of the previous start, Guard automatically skips hook registration from the next startup onward. Hook registration resumes automatically when the module version or OS build fingerprint (`Build.FINGERPRINT`) changes, or when the reset counter (`resetEpoch`) increases.

## Build

Release builds use R8 to shrink DEX code and resources and include native libraries only for `arm64-v8a`. This reduces APK size and the memory occupied by resident DEX code in the system process.

Run unit tests and lint, then build an unsigned release APK:

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

To produce an APK signed with a local key, run the following script. It performs the same checks and build, then signs and verifies the APK:

```sh
tools/build-release.sh
```

## Support development

If this project helps you, consider supporting my work on [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Support development](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
