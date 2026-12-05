# Vector Broadcast Guard

公式Vectorのブロードキャスト受信側が切断されたとき、Androidに残った受信登録を整理するlibxposedモジュールです。アプリのインストールや更新などで、切断済みの受信側への配信がAndroidのシステムプロセスに例外を起こす問題を防ぎます。

0.2.0からは、ADBの差分インストールでVectorのデーモンから見えなくなったモジュールAPKを、root権限でVector側のマウント空間へ複製します。Vector本体は変更しません。通常の全体更新では直接読めるAPKを複製しません。ソフトリブート後は既存の複製を利用し、起動時にも状態を再確認します。コピーした内容は元のAPKと照合し、モジュールが完全に削除されたときは複製も消します。

## 対応環境

Galaxy S26 Ultra（SM-S948Q、Android 17 / One UI 9、BZI9/BZJC）と公式Vector 2.2（3120、libxposed API 102）の環境を対象にしています。受信登録のフックは対応ファームウェアでのみ有効です。差分APK複製はGalaxyで単体手順を確認しましたが、0.2.0のAPKを導入した状態での更新・ソフトリブート通し試験はまだ行っていません。

## インストール

1. Releasesから署名済みAPKをインストールします。
2. Vectorのモジュール一覧で「Vector Broadcast Guard」を有効にし、システムフレームワーク（`system`）に適用します。
3. ソフトリブートしてシステムフレームワークに読み込ませます。
4. KernelSUで「Vector Broadcast Guard」にroot権限を許可します。これは差分APKの複製に必要です。

## ビルド

`./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` でテスト、Lint、未署名APKのビルドを実行できます。`tools/build-release.sh` はローカルの鍵で署名済みAPKを作ります。

## English

Vector Broadcast Guard retires disconnected broadcast receivers registered by official Vector. It prevents app install and update broadcasts from raising an exception in Android's system process when a Vector receiver has disconnected. Version 0.2.0 also mirrors incrementally installed module APKs into the mount namespace visible to Vector, without replacing Vector itself. Full installs retain their normal path. Grant the app root access in KernelSU for this repair.

Targets Galaxy S26 Ultra (SM-S948Q, Android 17 / One UI 9 BZI9/BZJC) and official Vector 2.2 (3120, libxposed API 102). Install the signed APK, enable it for the system framework (`system`), and perform a soft reboot. End-to-end validation of the 0.2.0 repair remains pending.
