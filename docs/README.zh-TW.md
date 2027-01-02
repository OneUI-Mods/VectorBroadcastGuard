# Vector Broadcast Guard

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/VectorBroadcastGuard/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/VectorBroadcastGuard/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases/latest)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | **繁體中文** | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

Vector Broadcast Guard 是專為官方 Vector 打造的無介面（headless）libxposed 模組。它沒有桌面圖示或應用程式介面，僅在背景清理已中斷的廣播接收器註冊，並確保在 ADB 增量安裝後 Vector 常駐程式仍可存取模組 APK。不會修改 Vector 本體。

## 主要功能

- **清理接收器註冊** — 當 Vector 接收端中斷連線時，解除 Android 中殘留的註冊，避免在安裝或更新應用程式時向已中斷的接收端派送廣播而導致系統程序發生例外。
- **APK 鏡像與驗證** — 系統側監看器偵測應用程式安裝與更新並通知 Guard。若 ADB 增量安裝使 Vector 常駐程式無法看見模組 APK，Guard 會以 root 權限將 APK 鏡像至常駐程式的掛載命名空間，並與原始 APK 核對一致性。
- **鏡像保留與清理** — 若軟重啟後常駐程式持續運作則保留鏡像；於一般完整更新或完全解除安裝模組時刪除不再需要的複本。
- **支援熱重載** — 更新 Vector Broadcast Guard 本身時，也能透過 Vector 的熱重載安全地重新套用 Hook。

更新後能否立即熱重載亦取決於各模組本身的支援狀態。

## 相容環境

- Android 17（API 37）以上，`arm64-v8a`（`minSdk = 37`，`targetSdk = 37`）
- 官方 Vector（libxposed API 102）
- 作用域：系統框架（`system`）
- 增量安裝後的 APK 鏡像需要 root 權限。

## 安裝方式

1. 從 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [Releases](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases) 安裝已簽章的發行版 APK。
2. 在 Vector 的模組清單中啟用 **Vector Broadcast Guard**，並套用至系統框架（`system`）。
3. 執行軟重啟，讓系統框架載入模組。
4. 在 KernelSU 或其他 root 管理工具中授予 **Vector Broadcast Guard** root 權限。

本模組為無介面設計，安裝後不會在主畫面或應用程式清單顯示設定圖示。

## 支援語言

Vector Broadcast Guard 是沒有應用程式介面的無介面（headless）模組，但 README 文件提供以下 **10 種語言**：

- 日語、英語、韓語、簡體中文、繁體中文、俄語、葡萄牙語（巴西）、印尼語、土耳其語、西班牙語

可透過頁面頂端的語言切換列檢視各語言版本。

## 相容性與開機循環保護

**依功能 DexKit 分析** — 不限制特定機型或單一組建，而是逐一驗證各功能目標方法的結構，僅啟用通過檢查的功能。一般啟動會重用持久化快取，僅在系統、韌體或模組更新使快取失效時才重新分析。

**開機循環保護** — `SystemServerCrashGuard` 會持久化記錄 `system_server` 的啟動狀態，於啟動 50 秒後標記為正常。若在此之前連續結束 3 次且每次重啟間隔皆在 600 秒內，下次啟動起將自動略過 Hook 註冊。當模組版本、系統 `Build.FINGERPRINT` 或重設計數（`resetEpoch`）變更時，抑止會自動解除。

## 建置

發行版本使用 R8 縮減 DEX 程式碼與資源，並僅包含 `arm64-v8a` 原生函式庫，以縮小 APK 體積並減少系統程序中常駐 DEX 的記憶體占用。

執行單元測試與 Lint，並建置未簽章發行版 APK：

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

若要使用本機金鑰簽章並驗證 APK，請執行下列腳本：

```sh
tools/build-release.sh
```

## 支持開發

如果這個專案對你有幫助，歡迎透過 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的開發工作。

[![支持開發](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
