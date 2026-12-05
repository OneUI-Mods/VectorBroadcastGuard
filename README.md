# Vector Broadcast Guard

公式Vectorのブロードキャスト受信側が切断されたとき、Androidに残った受信登録を整理するlibxposedモジュールです。アプリのインストールや更新などで、切断済みの受信側への配信がAndroidのシステムプロセスに例外を起こす問題を防ぎます。

ADBの差分インストールでVectorのデーモンから見えなくなったモジュールAPKを、root権限でVector側のマウント空間へ複製します。Vector本体は変更しません。system_serverでアプリ更新を検知してGuardへ明示的に通知し、通常の全体更新では複製を掃除します。ソフトリブート後もデーモンが残る場合は複製を維持します。複製した内容は元のAPKと照合し、モジュールの完全削除時には複製も消します。

## 対応環境

Galaxy S26 Ultra（SM-S948Q、Android 17 / One UI 9、BZK6）と公式Vector 2.2（libxposed API 102）の環境で検証しています。受信登録のフックはAndroid 17のm3qで、対象メソッドの構造を確認できた場合だけ有効になります。APKがVectorの名前空間から読めること、差分更新・全体更新・削除・ソフトリブート後の動作を実機で確認しました。個々のモジュールが更新直後に必ずホットリロードされるかは、各モジュールの対応状況にも依存します。

## インストール

1. Releasesから署名済みAPKをインストールします。
2. Vectorのモジュール一覧で「Vector Broadcast Guard」を有効にし、システムフレームワーク（`system`）に適用します。
3. ソフトリブートしてシステムフレームワークに読み込ませます。
4. KernelSUで「Vector Broadcast Guard」にroot権限を許可します。これは差分APKの複製に必要です。

## ビルド

`./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` でテスト、Lint、未署名APKのビルドを実行できます。`tools/build-release.sh` はローカルの鍵で署名済みAPKを作ります。

## English

Vector Broadcast Guard retires disconnected broadcast receivers registered by official Vector. It also mirrors incrementally installed module APKs into Vector's mount namespace without changing Vector itself. A system-server package watcher explicitly starts the repair. Full updates remove old mirrors; complete uninstall removes them as well. Grant the app root access in KernelSU.

Validated on Galaxy S26 Ultra (SM-S948Q, Android 17 / One UI 9 BZK6) with official Vector 2.2 (libxposed API 102). Install the signed APK, enable it for the system framework (`system`), grant root, and perform a soft reboot. Visibility of incremental and full installs, cleanup, and behavior after a soft reboot were tested. Whether an individual module hot reloads immediately also depends on that module.
