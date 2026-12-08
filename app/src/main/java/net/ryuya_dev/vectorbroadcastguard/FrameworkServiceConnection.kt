package net.ryuya_dev.vectorbroadcastguard

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * アプリプロセス側で libxposed API 102 サービスへ接続し、
 * RemotePreferences の同期および services.jar の事前ウォームアップを行うヘルパー。
 */
internal object FrameworkServiceConnection {
    private const val TAG = "VectorBroadcastGuard"
    private val registered = AtomicBoolean(false)

    @Volatile internal var guardRemotePrefs: SharedPreferences? = null

    private val worker: ThreadPoolExecutor by lazy {
        ThreadPoolExecutor(
            1,
            1,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            { task -> Thread(task, "VBG-ServiceSync").apply { isDaemon = true } },
        ).apply { allowCoreThreadTimeOut(true) }
    }

    /** XposedService の接続リスナーを登録する（Direct Boot 中でも安全に呼び出し可能）。 */
    fun register(context: Context) {
        if (!registered.compareAndSet(false, true)) return
        val appContext = context.applicationContext ?: context
        val deContext = appContext.createDeviceProtectedStorageContext()
        runCatching {
            XposedServiceHelper.registerListener(
                object : XposedServiceHelper.OnServiceListener {
                    override fun onServiceBind(service: XposedService) {
                        worker.execute {
                            try {
                                DexKitProvider.remoteCache = runCatching {
                                    service.getRemotePreferences(DexFeatureCache.REMOTE_GROUP)
                                }.getOrNull()
                                val remoteGuard = runCatching {
                                    service.getRemotePreferences(SystemServerCrashGuard.REMOTE_GROUP)
                                }.getOrNull()
                                guardRemotePrefs = remoteGuard
                                SystemServerCrashGuard.syncResetEpochToRemote(deContext, remoteGuard)
                                DexKitProvider.warmupAll(deContext)
                                Log.i(
                                    TAG,
                                    "SERVICE_CONNECTED api=${service.apiVersion} framework=${service.frameworkName}",
                                )
                            } catch (error: Throwable) {
                                Log.w(TAG, "SERVICE_SYNC_FAILED", error)
                            }
                        }
                    }

                    override fun onServiceDied(service: XposedService) {
                        DexKitProvider.remoteCache = null
                        guardRemotePrefs = null
                        Log.w(TAG, "SERVICE_DISCONNECTED")
                    }
                },
            )
        }.onFailure { error ->
            Log.w(TAG, "SERVICE_REGISTER_FAILED", error)
        }
    }

    /** クラッシュ保護のリセット世代番号をインクリメントして DE ストレージと RemotePreferences へ commit() する。 */
    fun resetCrashGuard(context: Context): Long =
        SystemServerCrashGuard.incrementResetEpoch(context, guardRemotePrefs)
}
