package net.ryuya_dev.vectorbroadcastguard

import android.os.Build
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam

class HookEntry : XposedModule() {
    private var loader: ClassLoader? = null
    private var registry: VectorBroadcastRegistry? = null

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        install(param.classLoader)
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val classLoader = loader ?: return false
        // Android may still hold one of our receivers. Keep its original hooks until it retires.
        if (registry?.hasReceivers() != false) return false
        param.setSavedInstanceState(classLoader)
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        if (!param.isSystemServer) return
        val classLoader = param.savedInstanceState as? ClassLoader ?: return
        if (install(classLoader)) {
            param.oldHookHandles.forEach { it.unhook() }
            Log.i(TAG, "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${android.os.Process.myPid()}")
        }
    }

    private fun install(classLoader: ClassLoader): Boolean {
        if (Build.VERSION.SDK_INT != 37 || Build.DISPLAY !in SUPPORTED_BUILDS) return false
        return runCatching {
            val hooks = VectorBroadcastRegistry(this, classLoader)
            hooks.install()
            registry = hooks
            loader = classLoader
            Log.i(TAG, "Vector receiver lifecycle hook ready build=${BuildConfig.VERSION_CODE}")
            true
        }.getOrElse { error ->
            Log.w(TAG, "Could not install the receiver lifecycle hook", error)
            false
        }
    }

    private companion object {
        const val TAG = "VectorBroadcastGuard"
        val SUPPORTED_BUILDS = setOf(
            "CP2A.260605.016.S948QOPU1BZI9",
            "CP2A.260605.016.S948QOPU1BZJC",
        )
    }
}
