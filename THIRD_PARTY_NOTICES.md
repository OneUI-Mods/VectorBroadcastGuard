# Vector Broadcast Guard のライセンス

本モジュールの独自コードには [MIT ライセンス](LICENSE) が適用されます。Copyright (c) 2026 ryuya0124

APK を ZIP として開くと、`assets/legal/` に[ライセンス一覧](app/src/main/assets/legal/THIRD-PARTY-NOTICES.txt)と各ライセンスの全文があります。
[PROJECT-MIT.txt](app/src/main/assets/legal/PROJECT-MIT.txt) はリポジトリ直下の `LICENSE` と同じ内容です。

## ランタイム依存

| 依存ライブラリとソース | ライセンス | APK に収録する本文 |
| --- | --- | --- |
| [`org.luckypray:dexkit:2.3.1`](https://github.com/LuckyPray/DexKit/tree/2.3.1) | LGPL-3.0 / Apache-2.0 | [DEXKIT-2.3.1.txt](app/src/main/assets/legal/DEXKIT-2.3.1.txt) |
| [`dev.rikka.ndk.thirdparty:cxx:1.2.0`](https://github.com/RikkaW/libcxx-prefab) | Apache-2.0 WITH LLVM-exception | [LIBCXX-1.2.0.txt](app/src/main/assets/legal/LIBCXX-1.2.0.txt) |
| [`com.google.flatbuffers:flatbuffers-java:23.5.26`](https://github.com/google/flatbuffers/tree/v23.5.26) | Apache-2.0 | [APACHE-2.0.txt](app/src/main/assets/legal/APACHE-2.0.txt) |
| [`io.github.libxposed:service:102.0.0`](https://github.com/libxposed/service) | Apache-2.0 | [APACHE-2.0.txt](app/src/main/assets/legal/APACHE-2.0.txt) |
| [`io.github.libxposed:interface:102.0.0`](https://github.com/libxposed/service) | Apache-2.0 | [APACHE-2.0.txt](app/src/main/assets/legal/APACHE-2.0.txt) |
| [`dev.ryuya.xposedkit:xposed-runtime-kit:0.2.3`](https://github.com/Android-Mods-Tools/xposed-runtime-kit/tree/v0.2.3) | MIT | [PROJECT-MIT.txt](app/src/main/assets/legal/PROJECT-MIT.txt) |
| [`org.jetbrains.kotlin:kotlin-stdlib:2.5.0`](https://github.com/JetBrains/kotlin/tree/v2.5.0/license) | Apache-2.0 / BSD-3-Clause / Boost-1.0 | [KOTLIN-2.5.0.txt](app/src/main/assets/legal/KOTLIN-2.5.0.txt) |

- **DexKit** のコアには LGPL-3.0-or-later、Kotlin ラッパーには Apache-2.0 が適用されます。LGPL v3 に組み込まれている GNU GPL v3（GPL-3.0）の全文も同じファイルに収録しています。
- **Xposed Runtime Kit** の著作権表示は Copyright (c) 2026 ryuya0124 です。本モジュールと同じ MIT 本文を使用しています。
- **Kotlin 標準ライブラリ** の本文には GWT、Guava、ThreeTen Backport、Boost 由来のコードに関する表示を含みます。

## アノテーションの推移依存

Kotlin 標準ライブラリ経由で [`org.jetbrains:annotations:13.0`](https://github.com/JetBrains/intellij-community) が `releaseRuntimeClasspath` に加わります。Apache-2.0 の本文は [APACHE-2.0.txt](app/src/main/assets/legal/APACHE-2.0.txt) に収録しています。
