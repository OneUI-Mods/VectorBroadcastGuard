package net.ryuya_dev.vectorbroadcastguard

import android.app.Activity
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
        if (action == Intent.ACTION_PACKAGE_ADDED && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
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
            val reset = FrameworkServiceConnection.resetCrashGuard(context)
            if (reset == null) {
                resultCode = Activity.RESULT_CANCELED
                resultData = "reset_failed"
                Log.w(TAG, "CRASH_GUARD_MANUAL_RESET_FAILED")
                return
            }
            resultCode = Activity.RESULT_OK
            resultData = "reset_epoch=${reset.epoch} remote_synced=${reset.synced}"
            Log.i(TAG, "CRASH_GUARD_MANUAL_RESET $resultData")
            return
        }

        val pending = goAsync()
        submitRepair(finish = pending::finish) {
            if (action in WARMUP_ACTIONS) {
                DexKitProvider.warmupAll(context.applicationContext ?: context)
            }
            val packages = when (action) {
                Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED,
                Intent.ACTION_PACKAGE_FULLY_REMOVED, ACTION_REPAIR, ACTION_CLEANUP ->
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
        recordCompletedPackages(mirrorPrefs(context), packages, result)
        when {
            result.timedOut -> Log.w(TAG, "Root repair timed out")
            result.exitCode != 0 -> Log.w(TAG, "Vector incremental repair failed (${result.exitCode}): $output")
            result.ioError != null -> Log.w(TAG, "Root repair I/O failed", result.ioError)
            else -> Log.i(TAG, "Vector incremental repair: $output")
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
        private var pendingMirrorWrite: SharedPreferences? = null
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
                        logWarning("Could not repair Vector's incremental APK view", error)
                    } finally {
                        finish()
                    }
                }
            } catch (error: Exception) {
                finish()
                logWarning("Could not schedule incremental APK repair", error)
            }
        }

        internal fun trackedModules(prefs: SharedPreferences): List<String> = synchronized(mirrorPrefsLock) {
            prefs.getStringSet("packages", emptySet()).orEmpty().toList()
        }

        /** 後続の失敗や出力の切り詰めがあっても、改行まで届いた対象パッケージの結果を反映する。 */
        internal fun recordCompletedPackages(prefs: SharedPreferences, packages: List<String>, result: ProcessRunResult) {
            val complete = result.output.substringBeforeLast('\n', "")
            if (complete.isNotEmpty()) recordMirrors(prefs, complete, packages.toSet())
        }

        internal fun recordMirrors(prefs: SharedPreferences, result: String, requested: Set<String>? = null) {
            synchronized(mirrorPrefsLock) {
                val tracked = prefs.getStringSet("packages", emptySet()).orEmpty().toMutableSet()
                var changed = false
                result.lineSequence().forEach { line ->
                    val packageName = line.substringAfter(' ', "")
                    if (!PACKAGE_NAME.matches(packageName) || requested != null && packageName !in requested) return@forEach
                    val updated = when (line.substringBefore(' ')) {
                        "Cleaned", "Removed" -> tracked.remove(packageName)
                        "Mirrored" -> tracked.add(packageName)
                        else -> false
                    }
                    if (updated) changed = true
                }
                if (!changed && pendingMirrorWrite !== prefs) return
                // 保存に失敗するとメモリ上だけ一致する場合があるため、次回も確定を試みる。
                pendingMirrorWrite = prefs
                check(prefs.edit().putStringSet("packages", HashSet(tracked)).commit()) {
                    "Could not persist mirrored packages"
                }
                pendingMirrorWrite = null
            }
        }
    }
}
