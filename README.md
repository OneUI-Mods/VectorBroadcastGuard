# Vector Broadcast Guard

公式Vectorのブロードキャスト受信側が切断されたとき、Androidに残った受信登録を整理するlibxposedモジュールです。アプリのインストールや更新などで、切断済みの受信側への配信がAndroidのシステムプロセスに例外を起こす問題を防ぎます。

## 対応環境

Galaxy S26 Ultra（SM-S948Q、Android 17 / One UI 9、BZI9）と公式Vector 2.2（3119、libxposed API 102）で確認しています。対応ファームウェアでのみフックが有効になります。

## インストール

1. Releasesから署名済みAPKをインストールします。
2. Vectorのモジュール一覧で「Vector Broadcast Guard」を有効にし、システムフレームワーク（`system`）に適用します。
3. ソフトリブートしてシステムフレームワークに読み込ませます。

## ビルド

`./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` でテスト、Lint、未署名APKのビルドを実行できます。`tools/build-release.sh` はローカルの鍵で署名済みAPKを作ります。

## English

Vector Broadcast Guard retires disconnected broadcast receivers registered by official Vector. It prevents app install and update broadcasts from raising an exception in Android's system process when a Vector receiver has disconnected.

Verified on Galaxy S26 Ultra (SM-S948Q, Android 17 / One UI 9 BZI9) and official Vector 2.2 (3119, libxposed API 102). Install the signed APK from Releases, enable it for the system framework (`system`) in Vector, and perform a soft reboot.
