# Vector Broadcast Guard

[日本語](README.md) · [English](README.en.md)

公式Vectorのブロードキャスト受信側が切断されたとき、Androidに残った受信登録を整理するlibxposedモジュールです。アプリのインストールや更新などで、切断済みの受信側への配信がAndroidのシステムプロセスに例外を起こす問題を防ぎます。

ADBの差分インストールでVectorのデーモンから見えなくなったモジュールAPKを、root権限でVector側のマウント空間へ複製します。Vector本体は変更しません。システム側でアプリ更新を検知してGuardへ明示的に通知し、通常の全体更新では複製を掃除します。ソフトリブート後もデーモンが残る場合は複製を維持します。複製した内容は元のAPKと照合し、モジュールの完全削除時には複製も消します。

## 対応環境

- Android 17（API 37）以降
- 公式Vector（libxposed API 102）

機種名や単一ビルドへの固定制限はありません。機能別のDexKit解析と永続キャッシュにより、対象メソッドの構造を確認できた機能だけを安全に有効化します。OSやファームウェアの更新時だけ再解析を行い、通常起動時はキャッシュを利用して軽量に動作します。個々のモジュールが更新直後に必ずホットリロードされるかは、各モジュールの対応状況にも依存します。

## インストール

1. Releasesから署名済みAPKをインストールします。
2. Vectorのモジュール一覧で「Vector Broadcast Guard」を有効にし、システムフレームワーク（`system`）に適用します。
3. ソフトリブートしてシステムフレームワークに読み込ませます。
4. KernelSUで「Vector Broadcast Guard」にroot権限を許可します。これは差分APKの複製に必要です。

## ビルド

`./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` でテスト、Lint、未署名APKのビルドを実行できます。`tools/build-release.sh` はローカルの鍵で署名済みAPKを作ります。
