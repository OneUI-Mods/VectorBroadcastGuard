package net.ryuya_dev.vectorbroadcastguard

import android.app.Application

/**
 * モジュールアプリのエントリポイント。
 * Direct Boot 中の起動でも安全に動作するよう、DE ストレージ前提で XposedService 連携を初期化する。
 */
class VectorGuardApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FrameworkServiceConnection.register(this)
    }
}
