package net.ryuya_dev.vectorbroadcastguard

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Process
import android.util.Log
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
    private val state = HotReloadState(PendingOldHooks(::logCleanupFailure), ::install)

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
            Process.myUid() == Process.SYSTEM_UID
        ) {
            // 初回登録の失敗はホストへ伝播させず、次の更新で再試行する。
            runCatching { state.start(param.classLoader) }
                .onFailure { Log.w(TAG, "Could not install the receiver lifecycle hook", it) }
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean =
        state.retire(param::setSavedInstanceState)

    override fun onHotReloaded(param: HotReloadedParam) {
        state.reinstall(param)
        Log.i(
            TAG,
            "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}",
        )
    }

    @SuppressLint("BlockedPrivateApi")
    private fun install(classLoader: ClassLoader): HotReloadController {
        check(Build.VERSION.SDK_INT >= 36) { "未対応の Android バージョンです" }
        // 抑止の解除判定に必要な世代だけを先に取得する。DexKit 用の取得はワーカーが行う。
        val guardRemote = runCatching { getRemotePreferences(SystemServerCrashGuard.REMOTE_GROUP) }.getOrNull()
        val resetEpoch = SystemServerCrashGuard.readRemoteResetEpoch(guardRemote)
        val attempt = checkNotNull(SystemServerCrashGuard.default.beginAttempt(resetEpoch)) {
            "CrashGuard により登録を抑止しました resetEpoch=$resetEpoch"
        }
        val (generation, cache) = attempt.registerHooks { transaction ->
            val activityThreadClass = classLoader.loadClass("android.app.ActivityThread")
            val activityThread = activityThreadClass.getDeclaredMethod("currentActivityThread").invoke(null)
            val systemContext = activityThreadClass.getDeclaredMethod("getSystemContext")
                .invoke(activityThread) as Context
            val backgroundThread = classLoader.loadClass("com.android.internal.os.BackgroundThread")
            val worker = backgroundThread.getDeclaredMethod("getHandler").invoke(null) as Handler
            val gate = HotReloadGate(::logCleanupFailure).apply { track() }
            val cache = DexFeatureCache.session(systemContext) { getRemotePreferences(DexFeatureCache.REMOTE_GROUP) }
            transaction.addCleanup { check(cache.awaitRetire()) }
            val packageWatcher = PackageUpdateWatcher(systemContext, worker)
            transaction.addCleanup { packageWatcher.run() }
            packageWatcher.register()
            val hooks = VectorBroadcastRegistry(this, classLoader, gate, cache)
            hooks.install(transaction)
            attempt.scheduleHealthy(worker)
            HotReloadController(
                loader = classLoader,
                hotReloadGate = gate,
                hasReceivers = hooks::hasReceivers,
                packageWatcher = packageWatcher,
                cancelAttempt = attempt::cancel,
                stopDex = { cache.awaitRetire() },
            ) to cache
        }
        cache.start()
        Log.i(TAG, "Vector receiver lifecycle hook ready build=${BuildConfig.VERSION_CODE}")
        return generation
    }

    private companion object {
        const val TAG = "VectorBroadcastGuard"

        fun logCleanupFailure(error: Throwable) {
            logWarning("Could not release a hook or watcher", error)
        }
    }
}
