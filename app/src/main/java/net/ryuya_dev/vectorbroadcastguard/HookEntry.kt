package net.ryuya_dev.vectorbroadcastguard

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Process
import android.util.Log
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import dev.ryuya.xposedkit.ProcessGuards
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

/**
 * system_server 向け Xposed モジュールエントリポイント。
 *
 * SystemServerCrashGuard によるブートループ抑止と起動 50 秒後の遅延健全化、
 * および DexFeatureCache の非同期キャッシュ解決（同期 IPC 回避）を統合管理する。
 */
class HookEntry : XposedModule() {
    private var processName: String? = null
    private var systemServerProcess: Boolean? = null
    private val pendingOldHooks = PendingOldHooks(::logCleanupFailure)

    @Volatile
    private var generation: HotReloadController? = null

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
        systemServerProcess = param.isSystemServer
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (ProcessGuards.isIsolatedProcess()) return
        val isSystem = systemServerProcess == true ||
            ProcessGuards.isEligibleSystemProcess(processName, param.isFirstPackage) ||
            (systemServerProcess == null && param.isFirstPackage)
        if (isSystem && param.packageName == "android" &&
            Process.myUid() == Process.SYSTEM_UID && generation?.loader == null
        ) {
            install(param.classLoader)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean =
        generation?.retire(param::setSavedInstanceState) ?: false

    override fun onHotReloaded(param: HotReloadedParam) {
        if (pendingOldHooks.reinstall(param, ::install)) {
            Log.i(
                TAG,
                "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}",
            )
        }
    }

    @SuppressLint("BlockedPrivateApi")
    @Synchronized
    private fun install(classLoader: ClassLoader): Boolean {
        if (generation != null) return false
        Log.i(TAG, "System-server entry sdk=${Build.VERSION.SDK_INT} build=${Build.DISPLAY}")
        // 機種名・単一SDK縛りは廃止し、Android 16+ で DexKit／ランタイム契約検証により安全に適用する。
        if (Build.VERSION.SDK_INT < 36) return false
        return runCatching {
            val activityThreadClass = classLoader.loadClass("android.app.ActivityThread")
            val activityThread = activityThreadClass.getDeclaredMethod("currentActivityThread").invoke(null)
            val systemContext = activityThreadClass.getDeclaredMethod("getSystemContext")
                .invoke(activityThread) as Context
            val backgroundThread = classLoader.loadClass("com.android.internal.os.BackgroundThread")
            val worker = backgroundThread.getDeclaredMethod("getHandler").invoke(null) as Handler

            // system_server 側の非同期解決と RemotePreferences 参照を初期化（登録スレッドで同期 IPC は行わない）。
            val dexRemote = runCatching { getRemotePreferences(DexFeatureCache.REMOTE_GROUP) }.getOrNull()
            DexFeatureCache.configure(systemContext, dexRemote)

            val guardRemote = runCatching { getRemotePreferences(SystemServerCrashGuard.REMOTE_GROUP) }.getOrNull()
            val resetEpoch = SystemServerCrashGuard.readRemoteResetEpoch(guardRemote)
            SystemServerCrashGuard.cancelScheduledHealthy()
            if (!SystemServerCrashGuard.default.beginAttempt(resetEpoch)) {
                Log.w(TAG, "CrashGuard suppressed system_server hook installation resetEpoch=$resetEpoch")
                return@runCatching false
            }

            val gate = HotReloadGate(::logCleanupFailure)
            gate.track()
            val transaction = HookTransaction(::logCleanupFailure)
            val packageWatcher = PackageUpdateWatcher(systemContext, worker)
            val next = transaction.commitOrRollback {
                transaction.addCleanup { packageWatcher.run() }
                packageWatcher.register()
                val hooks = VectorBroadcastRegistry(this, classLoader, gate)
                hooks.install(transaction)
                HotReloadController(
                    loader = classLoader,
                    hotReloadGate = gate,
                    hasReceivers = hooks::hasReceivers,
                    packageWatcher = packageWatcher,
                    clearPending = { SystemServerCrashGuard.default.clearPendingForHotReload() },
                    cancelHealthy = { SystemServerCrashGuard.cancelScheduledHealthy() },
                )
            }

            // 予約中の退避を避け、予約に失敗しても確定済みのフックを管理できるようにする。
            val scheduled = runCatching {
                SystemServerCrashGuard.scheduleHealthy(worker) {
                    SystemServerCrashGuard.default.markHealthy()
                }
            }
            generation = next
            scheduled.onFailure { Log.w(TAG, "Could not schedule CrashGuard health check", it) }
            Log.i(TAG, "Vector receiver lifecycle hook ready build=${BuildConfig.VERSION_CODE}")
            true
        }.getOrElse { error ->
            Log.w(TAG, "Could not install the receiver lifecycle hook", error)
            false
        }
    }

    private companion object {
        const val TAG = "VectorBroadcastGuard"

        fun logCleanupFailure(error: Throwable) {
            runCatching { Log.w(TAG, "Could not release a hook or watcher", error) }
        }
    }
}
