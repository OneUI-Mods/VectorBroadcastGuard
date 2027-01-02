# Vector Broadcast Guard

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/VectorBroadcastGuard/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/VectorBroadcastGuard/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases/latest)

**日本語** | [English](README.en.md) | [한국어](docs/README.ko.md) | [简体中文](docs/README.zh-CN.md) | [繁體中文](docs/README.zh-TW.md) | [Русский](docs/README.ru.md) | [Português (Brasil)](docs/README.pt-BR.md) | [Bahasa Indonesia](docs/README.id.md) | [Türkçe](docs/README.tr.md) | [Español](docs/README.es.md)

Vector Broadcast Guard は、公式 Vector 向けのヘッドレス libxposed モジュールです。ランチャーアイコンやアプリ UI は持たず、バックグラウンドで切断済みのブロードキャスト受信登録を整理し、ADB の差分インストール後も Vector デーモンからモジュール APK を参照できるようにします。Vector 本体は変更しません。

## 主な機能

- **受信登録の整理** — Vector の受信側が切断されると、Android に残った登録を解除します。アプリのインストールや更新時に、切断済みの受信側への配信が原因でシステムプロセスに例外が発生するのを防ぎます。
- **APK の複製と照合** — システム側でアプリのインストールや更新を検知し、Guard に通知します。ADB の差分インストールで Vector デーモンから見えなくなったモジュール APK を、root 権限でデーモンのマウント名前空間に複製し、元の APK と照合します。
- **複製の維持と削除** — ソフトリブート後もデーモンが動作していれば複製を維持します。通常の全体更新時やモジュールの完全削除時には、不要になった複製を削除します。
- **ホットリロード対応** — Vector Broadcast Guard 自身の更新時にも、Vector のホットリロードで安全にフックを再適用できます。

更新直後にホットリロードできるかどうかは、各モジュールの対応状況にも依存します。

## 対応環境

- Android 17（API 37）以降、`arm64-v8a`（`minSdk = 37`、`targetSdk = 37`）
- 公式 Vector（libxposed API 102）
- 対象スコープはシステムフレームワーク（`system`）
- 差分インストール時の APK 複製には root 権限が必要です。

## インストール

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) または [Releases](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases) から署名済みのリリース APK をインストールします。
2. Vector のモジュール一覧で **Vector Broadcast Guard** を有効にし、システムフレームワーク（`system`）に適用します。
3. ソフトリブートしてシステムフレームワークにモジュールを読み込ませます。
4. KernelSU などで **Vector Broadcast Guard** に root 権限を許可します。

本モジュールはヘッドレス構成のため、インストール後もホーム画面やアプリ一覧に設定アプリは表示されません。

## 対応言語

Vector Broadcast Guard はアプリ UI を持たないヘッドレスモジュールですが、README ドキュメントは以下の **全 10 言語** で提供しています。

- 日本語、English、한국어、简体中文、繁體中文、Русский、Português (Brasil)、Bahasa Indonesia、Türkçe、Español

ページ先頭の言語切替バーから各言語のドキュメントを閲覧できます。

## 互換性とブートループ保護

**機能別の DexKit 解析** — 特定の機種名や単一のビルドに制限せず、対象メソッドの構造を確認できた機能だけを有効にします。通常起動時は永続キャッシュを再利用し、OS・ファームウェア・モジュールの更新などでキャッシュが無効になった場合にだけ再解析します。

**ブートループ保護** — `SystemServerCrashGuard` は `system_server` の起動状態を永続化し、起動 50 秒後に正常起動を記録します。この記録前に 3 回連続で終了し、起動間隔がいずれも 600 秒以内なら、次の起動からフック登録を自動的に抑止します。モジュールのバージョン、OS の `Build.FINGERPRINT`、リセット世代（`resetEpoch`）のいずれかが更新されると、抑止は自動的に解除されます。

## ビルド

リリース APK は R8 で DEX とリソースを縮小し、ネイティブライブラリを `arm64-v8a` に限定しています。これにより、APK サイズとシステムプロセスに常駐する DEX のメモリ使用量を削減します。

単体テストと Lint を実行し、未署名のリリース APK をビルドします。

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

ローカルの鍵で署名した APK を作る場合は、同じテストとビルドに加えて署名と検証も行う次のスクリプトを実行します。

```sh
tools/build-release.sh
```

## 開発を応援する

このプロジェクトが役に立ったら、[GitHub Sponsors](https://github.com/sponsors/ryuya0124) で開発を応援していただけるとうれしいです。

[![開発を応援する](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
