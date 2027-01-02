package net.ryuya_dev.vectorbroadcastguard

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.CrashGuardPolicy
import dev.ryuya.xposedkit.CrashGuardState
import java.io.File
import java.util.Properties
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ThreadLocalRandom

/**
 * 最低 15 秒待ってから起動完了を 5 秒ごとに確認し、遅くとも 50 秒で正常起動として確定する。
 * 最初の試行を起点とする 600 秒の固定窓内で未完了の起動が 3 回続いたら、次のフック登録から抑止する。
 */
internal class SystemServerCrashGuard(
    private val stateFile: File = File(DEFAULT_STATE_FILE),
    private val moduleVersion: Int = BuildConfig.VERSION_CODE,
    private val fingerprint: String = safeFingerprint(),
    private val windowMs: Long = WINDOW_MS,
    private val maxConsecutiveFailures: Int = MAX_CONSECUTIVE_FAILURES,
    private val clock: () -> Long = System::currentTimeMillis,
    private val warnLogger: (String, Throwable?) -> Unit = ::logWarning,
) {
    // 書き込み元は system_server のみ。更新前後の別のクラスローダーからも同じロックを取る。
    private val fileLock = "VectorBroadcastGuard:${stateFile.absolutePath}".intern()

    internal data class GuardState(
        val moduleVersion: Int,
        val fingerprint: String,
        val resetEpoch: Long,
        val attemptId: Long,
        val consecutiveFailures: Int,
        val lastAttemptMs: Long,
        val blocked: Boolean,
    ) {
        val pending: Boolean get() = attemptId != 0L && !blocked
    }

    private data class Record(val state: CrashGuardState, val attemptId: Long)

    /** 抑止時は null を返す。保存できない場合も、従来どおり登録自体は許可する。 */
    fun beginAttempt(remoteResetEpoch: Long = 0L): Attempt? = synchronized(fileLock) {
        val previous = readRecord()
        val current = previous?.state ?: CrashGuardState()
        val epoch = maxOf(remoteResetEpoch, current.resetEpoch)
        val (allowed, next) = CrashGuardPolicy.evaluateBegin(
            current = current,
            moduleVersion = moduleVersion,
            scopeSignature = fingerprint,
            resetEpoch = epoch,
            nowMs = clock(),
            maxStrikes = maxConsecutiveFailures + 1,
            strikeWindowMs = windowMs,
        )
        if (!allowed) return@synchronized null
        if (next.disabled) {
            writeRecord(next, 0L)
            warnLogger("CRASH_GUARD_BLOCKED failures=$maxConsecutiveFailures windowMs=$windowMs version=$moduleVersion", null)
            return@synchronized null
        }

        val attemptId = sequence.updateAndGet { maxOf(1L, it + 1L, (previous?.attemptId ?: 0L) + 1L) }
        // 窓内の試行を取り消すときは未完了回数、窓の起点、直前の起動時刻を戻す。旧試行の識別子は復活させない。
        val rollback = if (next.strikes > 1) current else CrashGuardPolicy.evaluateHealthy(moduleVersion, fingerprint, epoch)
        Attempt(attemptId, rollback, writeRecord(next, attemptId))
    }

    /** タイマーと取り消しは試行ごとに排他し、実行中の永続化が終わるまで退避を完了させない。 */
    inner class Attempt internal constructor(
        val attemptId: Long,
        private val rollback: CrashGuardState,
        private val recorded: Boolean,
    ) {
        private var timerGeneration = 0L
        private var cancelHandle: CancelHandle? = null

        fun scheduleHealthy(handler: Handler) = scheduleHealthyWith { task, delay ->
            check(handler.postDelayed(task, delay)) { "健全化タイマーを予約できません" }
            return@scheduleHealthyWith { handler.removeCallbacks(task) }
        }

        @Synchronized
        internal fun scheduleHealthyWith(
            minDelayMs: Long = HEALTHY_MIN_DELAY_MS,
            maxDelayMs: Long = HEALTHY_DELAY_MS,
            pollIntervalMs: Long = HEALTHY_POLL_INTERVAL_MS,
            isBootCompleted: () -> Boolean = CrashGuardPolicy::isSystemBootCompleted,
            scheduler: (Runnable, Long) -> () -> Unit,
        ) {
            cancelTimer()
            val expectedGeneration = timerGeneration
            cancelHandle = CrashGuardPolicy.scheduleSystemHealthy(
                schedule = { delayMs, task ->
                    val remove = scheduler(task, delayMs)
                    CancelHandle { remove() }
                },
                onHealthy = Runnable {
                    // キットが内部ロックを解放した後で世代を確認し、永続化まで取り消しと排他する。
                    synchronized(this) {
                        if (timerGeneration != expectedGeneration) return@Runnable
                        cancelHandle = null
                        markHealthy()
                    }
                },
                minDelayMs = minDelayMs,
                maxDelayMs = maxDelayMs,
                pollIntervalMs = pollIntervalMs,
                isBootCompleted = isBootCompleted,
            )
        }

        @Synchronized
        fun cancelTimer() {
            timerGeneration += 1L
            cancelHandle?.cancel()
            cancelHandle = null
        }

        @Synchronized
        fun markHealthy(): Boolean =
            finish(CrashGuardPolicy.evaluateHealthy(moduleVersion, fingerprint, rollback.resetEpoch))

        @Synchronized
        fun cancel(): Boolean {
            cancelTimer()
            return finish(rollback)
        }

        private fun finish(replacement: CrashGuardState): Boolean = synchronized(fileLock) {
            if (!recorded) return@synchronized true
            val current = readRecord() ?: return@synchronized false
            if (current.attemptId != attemptId || current.state.moduleVersion != moduleVersion ||
                current.state.scopeSignature != fingerprint || current.state.resetEpoch != rollback.resetEpoch
            ) return@synchronized true
            writeRecord(replacement, 0L)
        }
    }

    fun readState(): GuardState? = synchronized(fileLock) {
        val record = readRecord() ?: return@synchronized null
        val state = record.state
        GuardState(
            moduleVersion = state.moduleVersion,
            fingerprint = state.scopeSignature,
            resetEpoch = state.resetEpoch,
            attemptId = record.attemptId,
            consecutiveFailures = when {
                state.disabled -> maxConsecutiveFailures
                record.attemptId != 0L -> (state.strikes - 1).coerceAtLeast(0)
                else -> state.strikes
            },
            lastAttemptMs = state.lastAttemptAtMs,
            blocked = state.disabled,
        )
    }

    // キットの公開ストレージ API では試行 ID を指定できないため、同じ形式で一括保存する。
    private fun readRecord(): Record? {
        if (!stateFile.isFile) return null
        return try {
            val data = Properties()
            stateFile.inputStream().use { data.load(it) }
            val last = data.getProperty("lastAttemptAtMs")?.toLongOrNull() ?: 0L
            val state = CrashGuardState(
                moduleVersion = data.getProperty("moduleVersion")?.toIntOrNull() ?: 0,
                scopeSignature = data.getProperty("fingerprint") ?: data.getProperty("scopeSignature")
                    ?: data.getProperty("hostSignature").orEmpty(),
                strikes = data.getProperty("strikes")?.toIntOrNull() ?: 0,
                disabled = data.getProperty("disabled").toBoolean(),
                resetEpoch = data.getProperty("resetEpoch")?.toLongOrNull() ?: 0L,
                lastAttemptAtMs = last,
                windowStartAtMs = data.getProperty("windowStartAtMs")?.toLongOrNull() ?: last,
            )
            // 旧形式で未完了だった試行は、新規に発行しない負の番号で区別する。
            val legacyId = if (state.strikes > 0 && !state.disabled) -1L else 0L
            Record(state, data.getProperty("attemptId")?.toLongOrNull() ?: legacyId)
        } catch (error: Exception) {
            warnLogger("CRASH_GUARD_READ_FAILED path=${stateFile.path}", error)
            null
        }
    }

    private fun writeRecord(state: CrashGuardState, attemptId: Long): Boolean {
        val temporary = File("${stateFile.path}.tmp")
        return try {
            val data = Properties().apply {
                setProperty("moduleVersion", state.moduleVersion.toString())
                setProperty("fingerprint", state.scopeSignature)
                setProperty("strikes", state.strikes.toString())
                setProperty("disabled", state.disabled.toString())
                setProperty("resetEpoch", state.resetEpoch.toString())
                setProperty("lastAttemptAtMs", state.lastAttemptAtMs.toString())
                setProperty("windowStartAtMs", state.windowStartAtMs.toString())
                setProperty("attemptId", attemptId.toString())
            }
            stateFile.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
            temporary.outputStream().use { output ->
                data.store(output, null)
                output.fd.sync()
            }
            check(temporary.renameTo(stateFile))
            true
        } catch (error: Exception) {
            temporary.delete()
            warnLogger("CRASH_GUARD_WRITE_FAILED path=${stateFile.path}", error)
            false
        }
    }

    data class ResetResult(val epoch: Long, val synced: Boolean)

    companion object {
        const val DEFAULT_STATE_FILE = "/data/system/vectorbroadcastguard_crash_guard.properties"
        const val REMOTE_GROUP = "crash_guard"
        const val LOCAL_PREFS_NAME = "crash_guard_control"
        const val KEY_RESET_EPOCH = "reset_epoch"
        const val WINDOW_MS = CrashGuardPolicy.DEFAULT_STRIKE_WINDOW_MS
        const val MAX_CONSECUTIVE_FAILURES = CrashGuardPolicy.DEFAULT_MAX_STRIKES
        const val HEALTHY_MIN_DELAY_MS = CrashGuardPolicy.DEFAULT_SYSTEM_BOOT_HEALTHY_MIN_DELAY_MS
        const val HEALTHY_DELAY_MS = CrashGuardPolicy.DEFAULT_SYSTEM_HEALTHY_DELAY_MS
        const val HEALTHY_POLL_INTERVAL_MS = CrashGuardPolicy.DEFAULT_SYSTEM_BOOT_POLL_INTERVAL_MS
        private val sequence = AtomicLong(ThreadLocalRandom.current().nextLong(1L, Long.MAX_VALUE / 2))
        val default: SystemServerCrashGuard by lazy { SystemServerCrashGuard() }

        private val resetLock = Any()
        // commit が失敗してもメモリ上は更新される。未保存の値を次の同期に使わない。
        private var failedLocal: Pair<SharedPreferences, Long>? = null
        private var pendingRemoteEpoch: Long? = null

        fun readRemoteResetEpoch(remotePrefs: SharedPreferences?): Long =
            runCatching { remotePrefs?.getLong(KEY_RESET_EPOCH, 0L) ?: 0L }.getOrDefault(0L)

        private fun localEpoch(prefs: SharedPreferences): Long =
            failedLocal?.takeIf { it.first === prefs }?.second ?: prefs.getLong(KEY_RESET_EPOCH, 0L)

        fun readLocalResetEpoch(context: Context): Long = synchronized(resetLock) {
            runCatching { localEpoch(deControlPrefs(context)) }.getOrDefault(0L)
        }

        fun incrementResetEpoch(context: Context, remote: SharedPreferences?): ResetResult? =
            runCatching { incrementResetEpoch(deControlPrefs(context), remote) }
                .onFailure { logWarning("CRASH_GUARD_LOCAL_RESET_FAILED", it) }.getOrNull()

        internal fun incrementResetEpoch(local: SharedPreferences, remote: SharedPreferences?): ResetResult? =
            synchronized(resetLock) {
                val previous = localEpoch(local)
                val next = maxOf(previous, readRemoteResetEpoch(remote)) + 1L
                if (!commitEpoch(local, next, "LOCAL_RESET")) {
                    failedLocal = local to previous
                    return@synchronized null
                }
                failedLocal = null
                pendingRemoteEpoch = next
                ResetResult(next, syncResetEpochToRemote(local, remote))
            }

        fun syncResetEpochToRemote(context: Context, remote: SharedPreferences?): Boolean =
            syncResetEpochToRemote(deControlPrefs(context), remote)

        internal fun syncResetEpochToRemote(local: SharedPreferences, remote: SharedPreferences?): Boolean =
            synchronized(resetLock) {
                if (remote == null) return@synchronized false
                val epoch = localEpoch(local)
                val current = readRemoteResetEpoch(remote)
                if (epoch > current || (epoch == current && pendingRemoteEpoch == epoch)) {
                    pendingRemoteEpoch = epoch
                    if (!commitEpoch(remote, epoch, "REMOTE_SYNC")) return@synchronized false
                }
                pendingRemoteEpoch = null
                true
            }

        private fun commitEpoch(prefs: SharedPreferences, epoch: Long, operation: String): Boolean {
            val result = runCatching { prefs.edit().putLong(KEY_RESET_EPOCH, epoch).commit() }
            if (result.getOrNull() == true) return true
            logWarning("CRASH_GUARD_${operation}_FAILED epoch=$epoch", result.exceptionOrNull())
            return false
        }

        private fun deControlPrefs(context: Context): SharedPreferences =
            context.createDeviceProtectedStorageContext()
                .getSharedPreferences(LOCAL_PREFS_NAME, Context.MODE_PRIVATE)

        internal fun safeFingerprint(): String =
            runCatching { Build.FINGERPRINT }.getOrNull().orEmpty().ifBlank { "unknown" }
    }
}
