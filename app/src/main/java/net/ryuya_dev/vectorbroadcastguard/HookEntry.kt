package net.ryuya_dev.vectorbroadcastguard

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Process
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

/**
 * system_server 向け Xposed モジュールエントリポイント。
 *
 * SystemServerCrashGuard によるブートループ抑止と起動 50 秒後の遅延健全化、
 * および DexFeatureCache の非同期キャッシュ解決（同期 IPC 回避）を統合管理する。
 */
class HookEntry : XposedModule() {
    private var loader: ClassLoader? = null
    private var registry: VectorBroadcastRegistry? = null
    private var watcher: PackageUpdateWatcher? = null

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName == "android" && Process.myUid() == Process.SYSTEM_UID && loader == null) {
            install(param.classLoader)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val classLoader = loader ?: return false
        // Android がまだ当モジュールの受信プロキシを保持している間は、引退するまで元のフックを維持する。
        if (watcher != null || registry?.hasReceivers() == true) return false
        // ホットリロード前に旧健全化タイマーを解除し、意図的な再読込をクラッシュ誤カウントしない。
        SystemServerCrashGuard.cancelScheduledHealthy()
        SystemServerCrashGuard.default.clearPendingForHotReload()
        param.setSavedInstanceState(classLoader)
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        if (!param.isSystemServer) return
        val classLoader = param.savedInstanceState as? ClassLoader ?: return
        if (install(classLoader)) {
            param.oldHookHandles.forEach { it.unhook() }
            Log.i(
                TAG,
                "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}",
            )
        }
    }

    @SuppressLint("BlockedPrivateApi")
    private fun install(classLoader: ClassLoader): Boolean {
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

            val packageWatcher = PackageUpdateWatcher(systemContext, worker).apply { register() }
            val hooks = VectorBroadcastRegistry(this, classLoader)
            try {
                hooks.install()
            } catch (error: Throwable) {
                packageWatcher.run()
                throw error
            }
            registry = hooks
            watcher = packageWatcher
            loader = classLoader

            // 起動 50 秒後にバックグラウンドスレッドで健全化を記録する。
            SystemServerCrashGuard.scheduleHealthy(worker) {
                SystemServerCrashGuard.default.markHealthy()
            }
            Log.i(TAG, "Vector receiver lifecycle hook ready build=${BuildConfig.VERSION_CODE}")
            true
        }.getOrElse { error ->
            Log.w(TAG, "Could not install the receiver lifecycle hook", error)
            false
        }
    }

    private companion object {
        const val TAG = "VectorBroadcastGuard"
    }
}
