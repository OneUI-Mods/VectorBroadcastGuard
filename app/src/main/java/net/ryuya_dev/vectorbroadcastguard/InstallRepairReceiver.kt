package net.ryuya_dev.vectorbroadcastguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Process
import android.util.Log
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Vector の隔離デーモン向けに IncFS 上のモジュール APK ミラーを修復し、
 * Direct Boot / 起動時の DexKit キャッシュ事前ウォームアップおよび
 * CrashGuard の安全な手動リセット経路を提供するレシーバ。
 */
class InstallRepairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == ACTION_REPAIR || action == ACTION_CLEANUP) {
            if (sentFromUid != Process.INVALID_UID &&
                sentFromUid !in setOf(Process.SYSTEM_UID, Process.ROOT_UID)
            ) {
                Log.w(TAG, "Rejected package repair request from uid=$sentFromUid")
                return
            }
        }
        if (action == ACTION_RESET_CRASH_GUARD) {
            if (sentFromUid != Process.INVALID_UID &&
                sentFromUid !in setOf(Process.SYSTEM_UID, Process.ROOT_UID, Process.SHELL_UID, Process.myUid())
            ) {
                Log.w(TAG, "Rejected crash guard reset request from uid=$sentFromUid")
                return
            }
            val nextEpoch = FrameworkServiceConnection.resetCrashGuard(context)
            resultData = "reset_epoch=$nextEpoch"
            Log.i(TAG, "CRASH_GUARD_MANUAL_RESET epoch=$nextEpoch")
            return
        }

        val pending = goAsync()
        submitRepair(finish = pending::finish) {
            if (action in WARMUP_ACTIONS) {
                DexKitProvider.warmupAll(context.applicationContext ?: context)
            }
            val packages = when (action) {
                Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED ->
                    listOfNotNull(intent.data?.schemeSpecificPart)
                ACTION_REPAIR, ACTION_CLEANUP -> listOfNotNull(intent.data?.schemeSpecificPart)
                Intent.ACTION_PACKAGE_FULLY_REMOVED ->
                    listOfNotNull(intent.data?.schemeSpecificPart)
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_MY_PACKAGE_REPLACED ->
                    trackedModules(mirrorPrefs(context)) + context.packageName
                else -> emptyList()
            }.filter { PACKAGE_NAME.matches(it) }.distinct()
            if (packages.isNotEmpty()) {
                Log.i(TAG, "Package repair event $action: count=${packages.size}")
                repair(
                    context,
                    packages,
                    action == Intent.ACTION_PACKAGE_FULLY_REMOVED || action == ACTION_CLEANUP,
                )
            }
        }
    }

    private fun mirrorPrefs(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences("mirrored_modules", Context.MODE_PRIVATE)

    private fun repair(context: Context, packages: List<String>, cleanup: Boolean) {
        // パッケージ名はシェルコマンドへ渡す前に PACKAGE_NAME 正規表現で厳格検証済み。
        val mode = if (cleanup) "--cleanup " else ""
        val script = context.assets.open("repair-incfs.sh").use { it.readBytes() }
        val process = ProcessBuilder("/system/bin/su", "-c", "sh -s -- $mode${packages.joinToString(" ")}")
            .redirectErrorStream(true)
            .start()
        val result = runProcessWithInput(process, script)
        val output = result.output.trim()
        when {
            result.timedOut -> Log.w(TAG, "Root repair timed out")
            result.exitCode != 0 -> Log.w(TAG, "Vector incremental repair failed (${result.exitCode}): $output")
            result.ioError != null -> Log.w(TAG, "Root repair I/O failed", result.ioError)
            else -> {
                // 出力上限で途切れたパッケージ名を別のパッケージとして記録しない。
                val records = if (result.truncated) result.output.substringBeforeLast('\n', "") else output
                recordMirrors(mirrorPrefs(context), records)
                Log.i(TAG, "Vector incremental repair: $output")
            }
        }
    }

    companion object {
        private const val TAG = "VectorBroadcastGuard"
        const val ACTION_REPAIR = "net.ryuya_dev.vectorbroadcastguard.REPAIR"
        const val ACTION_CLEANUP = "net.ryuya_dev.vectorbroadcastguard.CLEANUP"
        const val ACTION_RESET_CRASH_GUARD = "net.ryuya_dev.vectorbroadcastguard.RESET_CRASH_GUARD"
        private val WARMUP_ACTIONS = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
        private val PACKAGE_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
        private val mirrorPrefsLock = Any()
        private val repairExecutor = ThreadPoolExecutor(
            1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(),
            ThreadFactory { task -> Thread(task, "VectorInstallRepair") },
        ).apply { allowCoreThreadTimeOut(true) }

        /** 受信インスタンスをまたいで修復を直列化し、投入拒否時も保留を解除する。 */
        internal fun submitRepair(
            executor: Executor = repairExecutor,
            finish: () -> Unit,
            task: () -> Unit,
        ) {
            try {
                executor.execute {
                    try {
                        task()
                    } catch (error: Exception) {
                        runCatching { Log.w(TAG, "Could not repair Vector's incremental APK view", error) }
                    } finally {
                        finish()
                    }
                }
            } catch (error: Exception) {
                finish()
                runCatching { Log.w(TAG, "Could not schedule incremental APK repair", error) }
            }
        }

        internal fun trackedModules(prefs: SharedPreferences): List<String> = synchronized(mirrorPrefsLock) {
            prefs.getStringSet("packages", emptySet()).orEmpty().toList()
        }

        internal fun recordMirrors(prefs: SharedPreferences, result: String) {
            synchronized(mirrorPrefsLock) {
                val tracked = prefs.getStringSet("packages", emptySet()).orEmpty().toMutableSet()
                result.lineSequence().forEach { line ->
                    val packageName = line.substringAfter(' ', "").substringBefore(' ')
                    if (PACKAGE_NAME.matches(packageName)) {
                        when {
                            line.startsWith("Cleaned ") || line.startsWith("Removed ") -> tracked.remove(packageName)
                            line.startsWith("Mirrored ") -> tracked.add(packageName)
                        }
                    }
                }
                // ブロードキャスト完了直後にプロセスが終了しても、更新を失わないようにする。
                check(prefs.edit().putStringSet("packages", HashSet(tracked)).commit()) {
                    "Could not persist mirrored packages"
                }
            }
        }
    }
}
