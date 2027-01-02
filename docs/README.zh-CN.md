# Vector Broadcast Guard

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/VectorBroadcastGuard/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/VectorBroadcastGuard/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases/latest)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | **简体中文** | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

Vector Broadcast Guard 是面向官方 Vector 的无界面（headless）libxposed 模块。它没有桌面图标或应用界面，只在后台清理已断开的广播接收器注册，并在 ADB 增量安装后确保 Vector 守护进程仍可访问模块 APK。不会修改 Vector 本体。

## 主要功能

- **清理接收器注册** — 当 Vector 接收端断开连接时，解除 Android 中残留的注册，避免在安装或更新应用时向已断开的接收端分发广播而导致系统进程抛出异常。
- **APK 镜像与校验** — 系统侧监听应用安装与更新事件并通知 Guard。若 ADB 增量安装导致 Vector 守护进程无法访问模块 APK，Guard 会使用 root 权限将该 APK 镜像至守护进程的挂载命名空间，并与原 APK 校验一致性。
- **镜像保留与清理** — 若软重启后守护进程仍在运行，则保留镜像；在常规完整更新或彻底卸载模块时清理不再需要的副本。
- **支持热重载** — 更新 Vector Broadcast Guard 自身时，也可以通过 Vector 的热重载安全重新应用 Hook。

更新后能否立即热重载同时取决于各模块自身的支持情况。

## 环境要求

- Android 17（API 37）及以上，`arm64-v8a`（`minSdk = 37`，`targetSdk = 37`）
- 官方 Vector（libxposed API 102）
- 作用域：系统框架（`system`）
- 增量安装后的 APK 镜像需要 root 权限。

## 安装步骤

1. 从 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [Releases](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases) 安装已签名的发布版 APK。
2. 在 Vector 的模块列表中启用 **Vector Broadcast Guard**，并勾选系统框架（`system`）。
3. 执行软重启以让系统框架加载模块。
4. 在 KernelSU 或其他 root 管理器中为 **Vector Broadcast Guard** 授予 root 权限。

由于本模块为无界面设计，安装后不会在桌面或应用抽屉中出现设置图标。

## 支持语言

Vector Broadcast Guard 是无应用界面的无头（headless）模块，但 README 文档提供以下 **10 种语言**：

- 日语、英语、韩语、简体中文、繁体中文、俄语、葡萄牙语（巴西）、印度尼西亚语、土耳其语、西班牙语

可通过页面顶部的语言切换栏随时切换阅读。

## 兼容性与启动循环保护

**按功能 DexKit 分析** — 不限定特定机型或单一构建版本，而是针对每项功能校验目标方法结构，仅启用通过验证的功能。常规启动会复用持久化缓存，仅在系统、固件或模块更新导致缓存失效时重新分析。

**启动循环保护** — `SystemServerCrashGuard` 会持久化记录 `system_server` 的启动状态，并在启动 50 秒后标记为正常。若在此之前连续退出 3 次且每次重启间隔均不超过 600 秒，将从下次启动起自动跳过 Hook 注册。当模块版本、系统 `Build.FINGERPRINT` 或重置计数（`resetEpoch`）发生变化时，抑制会自动解除。

## 构建

发布版使用 R8 缩减 DEX 代码与资源，并仅保留 `arm64-v8a` 原生库，以减小 APK 体积并降低系统进程中常驻 DEX 的内存占用。

运行单元测试与 Lint，并构建未签名发布版 APK：

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

如需使用本地密钥签名并验证 APK，请运行以下脚本：

```sh
tools/build-release.sh
```

## 支持开发

如果这个项目对你有帮助，欢迎通过 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的开发工作。

[![支持开发](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
