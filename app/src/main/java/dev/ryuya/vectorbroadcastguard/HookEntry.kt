package dev.ryuya.vectorbroadcastguard

import android.content.Intent
import android.os.Build
import android.os.DeadObjectException
import android.os.Process
import android.util.Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam

class HookEntry : XposedModule() {
    private var loader: ClassLoader? = null

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        install(param.classLoader)
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val classLoader = loader ?: return false
        param.setSavedInstanceState(classLoader)
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        if (!param.isSystemServer) return
        val classLoader = param.savedInstanceState as? ClassLoader ?: return
        if (install(classLoader)) {
            param.oldHookHandles.forEach { it.unhook() }
            Log.i(TAG, "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
        }
    }

    private fun install(classLoader: ClassLoader): Boolean {
        if (Build.VERSION.SDK_INT != 37 || !Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
            return false
        }
        return runCatching {
            val applicationThread = classLoader.loadClass("android.app.ActivityThread\$ApplicationThread")
            val receiver = classLoader.loadClass("android.content.IIntentReceiver")
            val target = applicationThread.declaredMethods.single { method ->
                method.name == "scheduleRegisteredReceiver" && method.returnType == Void.TYPE &&
                    method.parameterTypes.getOrNull(0) == receiver &&
                    method.parameterTypes.getOrNull(1) == Intent::class.java
            }
            hook(target).setId("same-process-dead-broadcast-receiver")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    try {
                        chain.proceed()
                    } catch (failure: DeadObjectException) {
                        if (!DeadReceiverDelivery.canSkip(failure, Thread.currentThread().name)) {
                            throw failure
                        }
                        Log.w(TAG, "Broadcast to a dead receiver skipped")
                        null
                    }
                }
            loader = classLoader
            Log.i(TAG, "Broadcast delivery guard ready build=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
            true
        }.getOrElse { failure ->
            Log.w(TAG, "Could not install the broadcast delivery guard", failure)
            false
        }
    }

    private companion object {
        const val TAG = "VectorBroadcastGuard"
    }
}
