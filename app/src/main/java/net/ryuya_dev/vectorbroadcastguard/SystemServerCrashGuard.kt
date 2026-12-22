package net.ryuya_dev.vectorbroadcastguard

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.util.Log
import dev.ryuya.xposedkit.CrashGuardPolicy
import dev.ryuya.xposedkit.CrashGuardState
import dev.ryuya.xposedkit.CrashGuardStorage
import java.io.File

/**
 * system_server 向けブートループ防止ガード。
 *
 * 起動 50 秒後の正常確認前に 3 回連続で終了し、各試行の間隔が 600 秒以内なら、
 * 次回以降のフック登録を自動抑止する。
 * モジュール版更新・Build.FINGERPRINT 更新・RemotePreferences の resetEpoch 更新で自動解除する。
 */
internal class SystemServerCrashGuard(
    private val stateFile: File = File(DEFAULT_STATE_FILE),
    private val moduleVersion: Int = BuildConfig.VERSION_CODE,
    private val fingerprint: String = safeFingerprint(),
    private val windowMs: Long = WINDOW_MS,
    private val maxConsecutiveFailures: Int = MAX_CONSECUTIVE_FAILURES,
    private val clock: () -> Long = System::currentTimeMillis,
    private val warnLogger: (String, Throwable?) -> Unit = ::defaultWarnLog,
) {
    /** 既存の呼び出し側に返すクラッシュ保護状態。 */
    internal data class GuardState(
        val moduleVersion: Int,
        val fingerprint: String,
        val resetEpoch: Long,
        val pending: Boolean,
        val consecutiveFailures: Int,
        val lastAttemptMs: Long,
        val blocked: Boolean,
        val lastHealthyMs: Long,
    )

    /**
     * フック登録の試行を開始する。
     *
     * @param remoteResetEpoch RemotePreferences から読み取った手動リセット世代番号。
     * @return フック登録を許可する場合は true、保護発動中により抑止する場合は false。
     */
    @Synchronized
    fun beginAttempt(remoteResetEpoch: Long = 0L): Boolean {
        val previous = readKitState()
        val effectiveEpoch = maxOf(remoteResetEpoch, previous?.resetEpoch ?: 0L)
        // 連続失敗の判定期間は、従来どおり直前の試行から数える。
        val current = previous?.copy(windowStartAtMs = previous.lastAttemptAtMs) ?: CrashGuardState()
        val (allowed, next) = CrashGuardPolicy.evaluateBegin(
            current = current,
            moduleVersion = moduleVersion,
            scopeSignature = fingerprint,
            resetEpoch = effectiveEpoch,
            nowMs = clock(),
            maxStrikes = maxConsecutiveFailures + 1,
            strikeWindowMs = windowMs,
        )
        if (!allowed) return false
        if (!writeState(next)) return true

        // ライブラリは上限に達した試行自体を許可するが、ここではその回から抑止する。
        if (next.disabled) {
            warnLogger(
                "CRASH_GUARD_BLOCKED failures=$maxConsecutiveFailures windowMs=$windowMs version=$moduleVersion",
                null,
            )
        }
        return !next.disabled
    }

    /** 起動後 50 秒経過しシステムが安定稼働したことを記録する。 */
    @Synchronized
    fun markHealthy() {
        val previous = readKitState()
        writeState(CrashGuardPolicy.evaluateHealthy(moduleVersion, fingerprint, previous?.resetEpoch ?: 0L))
    }

    /** ホットリロード直後の再試行で失敗回数が増えないよう、進行中の試行を差し引く。 */
    @Synchronized
    fun clearPendingForHotReload() {
        val kit = readKitState() ?: return
        if (!kit.disabled && kit.strikes > 0) {
            writeState(kit.copy(strikes = kit.strikes - 1))
        }
    }

    /** 進行中の試行を失敗回数に含めず、従来の形式で状態を返す。 */
    @Synchronized
    fun readState(): GuardState? {
        val kit = readKitState() ?: return null
        return GuardState(
            moduleVersion = kit.moduleVersion,
            fingerprint = kit.scopeSignature,
            resetEpoch = kit.resetEpoch,
            pending = !kit.disabled && kit.strikes > 0,
            consecutiveFailures = if (kit.disabled) maxConsecutiveFailures else (kit.strikes - 1).coerceAtLeast(0),
            lastAttemptMs = kit.lastAttemptAtMs,
            blocked = kit.disabled,
            lastHealthyMs = 0L,
        )
    }

    private fun readKitState(): CrashGuardState? {
        if (!stateFile.isFile) return null
        return CrashGuardStorage.read(
            stateFile,
            signatureKey = PROP_FINGERPRINT,
            onWarn = { msg, err -> warnLogger("CRASH_GUARD_READ_FAILED path=${stateFile.path} $msg", err) },
        )
    }

    private fun writeState(state: CrashGuardState): Boolean =
        CrashGuardStorage.write(
            stateFile,
            state,
            signatureKey = PROP_FINGERPRINT,
            onWarn = { msg, err -> warnLogger("CRASH_GUARD_WRITE_FAILED path=${stateFile.path} $msg", err) },
        )

    companion object {
        private const val TAG = "VectorBroadcastGuard"
        const val DEFAULT_STATE_FILE = "/data/system/vectorbroadcastguard_crash_guard.properties"
        const val REMOTE_GROUP = "crash_guard"
        const val LOCAL_PREFS_NAME = "crash_guard_control"
        const val KEY_RESET_EPOCH = "reset_epoch"
        const val WINDOW_MS = CrashGuardPolicy.DEFAULT_STRIKE_WINDOW_MS
        const val MAX_CONSECUTIVE_FAILURES = CrashGuardPolicy.DEFAULT_MAX_STRIKES
        const val HEALTHY_DELAY_MS = CrashGuardPolicy.DEFAULT_SYSTEM_HEALTHY_DELAY_MS

        private const val PROP_FINGERPRINT = "fingerprint"

        val default: SystemServerCrashGuard by lazy { SystemServerCrashGuard() }

        private val timerLock = Any()
        private var cancelPendingTimer: (() -> Unit)? = null
        private val resetLock = Any()

        /** バックグラウンドハンドラ上で 50 秒後の健全化タスクを予約する。既存タイマーがあれば先に解除する。 */
        fun scheduleHealthy(
            handler: Handler,
            delayMs: Long = HEALTHY_DELAY_MS,
            action: () -> Unit,
        ) {
            scheduleHealthyWith(delayMs, action) { runnable, delay ->
                handler.postDelayed(runnable, delay)
                ; { handler.removeCallbacks(runnable) }
            }
        }

        /** テスト差し替え可能なスケジューラ経由で遅延健全化タスクを予約する。 */
        internal fun scheduleHealthyWith(
            delayMs: Long = HEALTHY_DELAY_MS,
            action: () -> Unit,
            scheduler: (Runnable, Long) -> () -> Unit,
        ) {
            synchronized(timerLock) {
                cancelPendingTimer?.invoke()
                cancelPendingTimer = null
                lateinit var task: Runnable
                task = Runnable {
                    synchronized(timerLock) {
                        cancelPendingTimer = null
                    }
                    action()
                }
                cancelPendingTimer = scheduler(task, delayMs)
            }
        }

        /** 予約済みの健全化タイマーを確実に解除する（ホットリロード時および再初期化時用）。 */
        fun cancelScheduledHealthy() {
            synchronized(timerLock) {
                cancelPendingTimer?.invoke()
                cancelPendingTimer = null
            }
        }

        /** RemotePreferences からリセット世代番号を読み取る（未接続・失敗時は 0）。 */
        fun readRemoteResetEpoch(remotePrefs: SharedPreferences?): Long =
            runCatching { remotePrefs?.getLong(KEY_RESET_EPOCH, 0L) ?: 0L }.getOrDefault(0L)

        /** アプリ側 DE ストレージからローカルのリセット世代番号を読み取る。 */
        fun readLocalResetEpoch(context: Context): Long = runCatching {
            deControlPrefs(context).getLong(KEY_RESET_EPOCH, 0L)
        }.getOrDefault(0L)

        /**
         * 手動リセットを実行し、resetEpoch をインクリメントして DE ストレージと RemotePreferences へ
         * 同期 commit() で永続化する。
         */
        fun incrementResetEpoch(context: Context, remotePrefs: SharedPreferences?): Long =
            synchronized(resetLock) {
                val localPrefs = deControlPrefs(context)
                val currentLocal = localPrefs.getLong(KEY_RESET_EPOCH, 0L)
                val currentRemote = readRemoteResetEpoch(remotePrefs)
                val nextEpoch = maxOf(currentLocal, currentRemote) + 1L
                localPrefs.edit().putLong(KEY_RESET_EPOCH, nextEpoch).commit()
                if (remotePrefs != null) {
                    runCatching {
                        remotePrefs.edit().putLong(KEY_RESET_EPOCH, nextEpoch).commit()
                    }.onFailure { error ->
                        defaultWarnLog("CRASH_GUARD_REMOTE_RESET_FAILED epoch=$nextEpoch", error)
                    }
                }
                nextEpoch
            }

        /** ローカル DE ストレージに保持された resetEpoch を XposedService 接続後の RemotePreferences へ同期する。 */
        fun syncResetEpochToRemote(context: Context, remotePrefs: SharedPreferences?) {
            if (remotePrefs == null) return
            synchronized(resetLock) {
                val localEpoch = readLocalResetEpoch(context)
                val remoteEpoch = readRemoteResetEpoch(remotePrefs)
                if (localEpoch > remoteEpoch) {
                    runCatching {
                        remotePrefs.edit().putLong(KEY_RESET_EPOCH, localEpoch).commit()
                    }.onFailure { error ->
                        defaultWarnLog("CRASH_GUARD_REMOTE_SYNC_FAILED epoch=$localEpoch", error)
                    }
                }
            }
        }

        private fun deControlPrefs(context: Context): SharedPreferences =
            context.createDeviceProtectedStorageContext()
                .getSharedPreferences(LOCAL_PREFS_NAME, Context.MODE_PRIVATE)

        internal fun safeFingerprint(): String =
            runCatching { Build.FINGERPRINT }.getOrNull().orEmpty().ifBlank { "unknown" }

        private fun defaultWarnLog(message: String, error: Throwable?) {
            runCatching {
                if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
            }
        }
    }
}
