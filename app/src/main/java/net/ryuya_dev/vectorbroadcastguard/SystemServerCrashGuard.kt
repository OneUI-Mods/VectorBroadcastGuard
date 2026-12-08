package net.ryuya_dev.vectorbroadcastguard

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

/**
 * system_server 向けブートループ防止ガード。
 *
 * /data/system/vectorbroadcastguard_crash_guard.properties へ一時ファイル＋fd.sync()＋原子リネームで
 * 起動状態を永続化し、600 秒以内に 3 回連続で健全化（起動 50 秒後の markHealthy）前に終了した場合は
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
    /** 永続化されるクラッシュ保護状態。 */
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
        val now = clock()
        val previous = readState()
        val versionChanged = previous != null && previous.moduleVersion != moduleVersion
        val fingerprintChanged = previous != null && previous.fingerprint != fingerprint
        val resetChanged = previous != null && remoteResetEpoch > previous.resetEpoch
        val effectiveEpoch = maxOf(remoteResetEpoch, previous?.resetEpoch ?: 0L)

        if (previous == null || versionChanged || fingerprintChanged || resetChanged) {
            val fresh = GuardState(
                moduleVersion = moduleVersion,
                fingerprint = fingerprint,
                resetEpoch = effectiveEpoch,
                pending = true,
                consecutiveFailures = 0,
                lastAttemptMs = now,
                blocked = false,
                lastHealthyMs = 0L,
            )
            writeState(fresh)
            return true
        }

        if (previous.blocked) {
            return false
        }

        if (previous.pending) {
            val withinWindow = now >= previous.lastAttemptMs && (now - previous.lastAttemptMs) <= windowMs
            val nextFailures = if (withinWindow) previous.consecutiveFailures + 1 else 0
            if (nextFailures >= maxConsecutiveFailures) {
                val blockedState = previous.copy(
                    resetEpoch = effectiveEpoch,
                    pending = false,
                    consecutiveFailures = nextFailures,
                    lastAttemptMs = now,
                    blocked = true,
                )
                writeState(blockedState)
                warnLogger(
                    "CRASH_GUARD_BLOCKED failures=$nextFailures windowMs=$windowMs version=$moduleVersion",
                    null,
                )
                return false
            }
            val retryState = previous.copy(
                resetEpoch = effectiveEpoch,
                pending = true,
                consecutiveFailures = nextFailures,
                lastAttemptMs = now,
                blocked = false,
            )
            writeState(retryState)
            return true
        }

        val nextAttempt = previous.copy(
            resetEpoch = effectiveEpoch,
            pending = true,
            lastAttemptMs = now,
            blocked = false,
        )
        writeState(nextAttempt)
        return true
    }

    /** 起動後 50 秒経過しシステムが安定稼働したことを記録する。 */
    @Synchronized
    fun markHealthy() {
        val now = clock()
        val previous = readState()
        val healthy = GuardState(
            moduleVersion = moduleVersion,
            fingerprint = fingerprint,
            resetEpoch = previous?.resetEpoch ?: 0L,
            pending = false,
            consecutiveFailures = 0,
            lastAttemptMs = previous?.lastAttemptMs ?: now,
            blocked = false,
            lastHealthyMs = now,
        )
        writeState(healthy)
    }

    /** ホットリロード移行時に進行中フラグのみを安全に解除し、誤カウントを防ぐ。 */
    @Synchronized
    fun clearPendingForHotReload() {
        val previous = readState() ?: return
        if (!previous.pending) return
        writeState(previous.copy(pending = false))
    }

    /** 現在の永続化状態を読み取る（読み込み不可時は null）。 */
    @Synchronized
    fun readState(): GuardState? {
        if (!stateFile.isFile) return null
        return try {
            val props = Properties()
            FileInputStream(stateFile).use { props.load(it) }
            GuardState(
                moduleVersion = props.getProperty(PROP_MODULE_VERSION)?.toIntOrNull() ?: return null,
                fingerprint = props.getProperty(PROP_FINGERPRINT) ?: return null,
                resetEpoch = props.getProperty(PROP_RESET_EPOCH)?.toLongOrNull() ?: 0L,
                pending = props.getProperty(PROP_PENDING)?.toBooleanStrictOrNull() ?: false,
                consecutiveFailures = props.getProperty(PROP_CONSECUTIVE_FAILURES)?.toIntOrNull() ?: 0,
                lastAttemptMs = props.getProperty(PROP_LAST_ATTEMPT_MS)?.toLongOrNull() ?: 0L,
                blocked = props.getProperty(PROP_BLOCKED)?.toBooleanStrictOrNull() ?: false,
                lastHealthyMs = props.getProperty(PROP_LAST_HEALTHY_MS)?.toLongOrNull() ?: 0L,
            )
        } catch (error: Throwable) {
            warnLogger("CRASH_GUARD_READ_FAILED path=${stateFile.path}", error)
            null
        }
    }

    private fun writeState(state: GuardState) {
        val temp = File("${stateFile.path}.tmp")
        try {
            stateFile.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            val props = Properties().apply {
                setProperty(PROP_MODULE_VERSION, state.moduleVersion.toString())
                setProperty(PROP_FINGERPRINT, state.fingerprint)
                setProperty(PROP_RESET_EPOCH, state.resetEpoch.toString())
                setProperty(PROP_PENDING, state.pending.toString())
                setProperty(PROP_CONSECUTIVE_FAILURES, state.consecutiveFailures.toString())
                setProperty(PROP_LAST_ATTEMPT_MS, state.lastAttemptMs.toString())
                setProperty(PROP_BLOCKED, state.blocked.toString())
                setProperty(PROP_LAST_HEALTHY_MS, state.lastHealthyMs.toString())
            }
            FileOutputStream(temp).use { out ->
                props.store(out, "VectorBroadcastGuard SystemServerCrashGuard")
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(stateFile)) {
                temp.delete()
                warnLogger("CRASH_GUARD_RENAME_FAILED path=${stateFile.path}", null)
            }
        } catch (error: Throwable) {
            runCatching { temp.delete() }
            warnLogger("CRASH_GUARD_WRITE_FAILED path=${stateFile.path}", error)
        }
    }

    companion object {
        private const val TAG = "VectorBroadcastGuard"
        const val DEFAULT_STATE_FILE = "/data/system/vectorbroadcastguard_crash_guard.properties"
        const val REMOTE_GROUP = "crash_guard"
        const val LOCAL_PREFS_NAME = "crash_guard_control"
        const val KEY_RESET_EPOCH = "reset_epoch"
        const val WINDOW_MS = 600_000L
        const val MAX_CONSECUTIVE_FAILURES = 3
        const val HEALTHY_DELAY_MS = 50_000L

        private const val PROP_MODULE_VERSION = "module_version"
        private const val PROP_FINGERPRINT = "fingerprint"
        private const val PROP_RESET_EPOCH = "reset_epoch"
        private const val PROP_PENDING = "pending"
        private const val PROP_CONSECUTIVE_FAILURES = "consecutive_failures"
        private const val PROP_LAST_ATTEMPT_MS = "last_attempt_ms"
        private const val PROP_BLOCKED = "blocked"
        private const val PROP_LAST_HEALTHY_MS = "last_healthy_ms"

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
