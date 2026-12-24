package net.ryuya_dev.vectorbroadcastguard

import android.annotation.SuppressLint
import android.content.IIntentReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import android.util.Log
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.InlineDeoptimizer
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal class VectorBroadcastRegistry(
    private val module: XposedModule,
    private val loader: ClassLoader,
    private val hotReloadGate: HotReloadGate = HotReloadGate(),
) {
    private val receivers = ConcurrentHashMap<IBinder, VectorReceiverRelay>()

    // system_server が管理しているバックグラウンドスレッドを共有する。
    private val getBackgroundHandler = resolveBackgroundHandler()
    private val worker: Handler by lazy { getBackgroundHandler.invoke(null) as Handler }

    // system_server 内の非公開 API を参照する。
    @SuppressLint("BlockedPrivateApi")
    private fun resolveBackgroundHandler() =
        loader.loadClass("com.android.internal.os.BackgroundThread")
            .getDeclaredMethod("getHandler")

    fun hasReceivers(): Boolean = receivers.isNotEmpty()

    fun install(transaction: HookTransaction) {
        val controllerName = BroadcastDexResolvers.resolveController()?.controllerClass
            ?: "com.android.server.am.BroadcastController"
        val controller = loader.loadClass(controllerName)
        val register = controller.declaredMethods.single { method ->
            method.name == "registerReceiverWithFeatureTraced" &&
                method.returnType == Intent::class.java && method.parameterCount == 9 &&
                method.parameterTypes[0].name == "android.app.IApplicationThread" &&
                method.parameterTypes[1] == String::class.java &&
                method.parameterTypes[4] == IIntentReceiver::class.java &&
                method.parameterTypes[5] == IntentFilter::class.java
        }
        val unregister = controller.getDeclaredMethod(
            "unregisterReceiverTraced", IIntentReceiver::class.java
        )
        val retirement = ReceiverRetirement(loader, controller)
        transaction.addHook(
            module.hook(unregister).setId("vector-unregister-receiver")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        val receiver = chain.getArg(0) as? IIntentReceiver
                        val relay = receiver?.let { receivers[it.asBinder()] }
                            ?: return@invoke chain.proceed()
                        // 登録処理が終わり次第、リレーが通常の登録解除を行う。
                        relay.close()
                        null
                    }
                },
        )
        transaction.addHook(
            module.hook(register).setId("vector-register-receiver")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        val remote = chain.getArg(4) as? IIntentReceiver
                            ?: return@invoke chain.proceed()
                        val binder = remote.asBinder()
                        val appThread = chain.getArg(0) as? IInterface
                        if (binder is Binder || appThread?.asBinder() !is Binder ||
                            chain.getArg(1) != "android" || !isVectorCaller()
                        ) return@invoke chain.proceed()

                        val owner = checkNotNull(chain.thisObject)
                        val relay = receivers.computeIfAbsent(binder) {
                            val registration = retirement.Registration(owner)
                            VectorReceiverRelay(
                                remote = remote,
                                worker = worker,
                                unregister = { retired ->
                                    try {
                                        registration.unregister(retired) {
                                            unregister.invoke(owner, retired)
                                        }
                                    } finally {
                                        receivers.remove(binder, retired)
                                    }
                                },
                                finishAbandoned = registration::finishAbandoned,
                            )
                        }
                        if (!relay.beginRegistration()) return@invoke null
                        var accepted = false
                        try {
                            val args = chain.args.toTypedArray()
                            args[4] = relay
                            val result = chain.proceed(args)
                            accepted = true
                            result
                        } finally {
                            relay.finishRegistration(accepted)
                        }
                    }
                },
        )

        // 両フックの登録後にリフレクションだけで最適化を解除し、失敗しても登録を維持する。
        runCatching {
            InlineDeoptimizer.deoptimizeClasses(
                module,
                controller,
                onError = { member, error ->
                    Log.w("VectorBroadcastGuard", "最適化解除に失敗しました: $member", error)
                },
            )
        }.onFailure { error ->
            Log.w("VectorBroadcastGuard", "最適化解除に失敗しました: $controllerName", error)
        }
    }

    private fun isVectorCaller(): Boolean {
        val uid = Binder.getCallingUid()
        val pid = Binder.getCallingPid()
        if ((uid != Process.ROOT_UID && uid != Process.SYSTEM_UID) ||
            pid <= 0 || pid == Process.myPid()
        ) return false
        return try {
            FileInputStream("/proc/$pid/cmdline").use { stream ->
                val bytes = ByteArray(64)
                val count = stream.read(bytes)
                val end = bytes.indexOf(0)
                count > 0 && end in 1 until count &&
                    String(bytes, 0, end, Charsets.US_ASCII) == "vectord"
            }
        } catch (_: IOException) {
            false
        } catch (error: SecurityException) {
            Log.w("VectorBroadcastGuard", "Vector caller identity unavailable", error)
            false
        }
    }
}
