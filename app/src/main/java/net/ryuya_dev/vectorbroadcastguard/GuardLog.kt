package net.ryuya_dev.vectorbroadcastguard

import android.util.Log

/** 警告の出力に失敗してもホストの起動や残りの解除処理を妨げない。 */
internal fun logWarning(message: String, error: Throwable?) {
    try {
        if (error == null) Log.w("VectorBroadcastGuard", message)
        else Log.w("VectorBroadcastGuard", message, error)
    } catch (_: RuntimeException) {
        // ログを利用できない環境でも元の例外を維持する。
    }
}
