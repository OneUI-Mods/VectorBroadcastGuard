package net.ryuya_dev.vectorbroadcastguard

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 通知時に世代を進め、両方の設定の公開と破棄は同じ直列ワーカーだけで行う。 */
internal class ServiceConnections<S : Any>(
    private val worker: Executor,
    private val preferences: (S, String) -> SharedPreferences?,
    private val connected: (S) -> Unit,
) {
    data class Connection<S>(
        val generation: Long,
        val service: S,
        val dex: SharedPreferences?,
        val guard: SharedPreferences?,
    )

    private var generation = 0L
    private var expected: S? = null
    private var active: Connection<S>? = null

    val current: Connection<S>?
        @Synchronized get() = active?.takeIf { it.generation == generation && it.service === expected }

    @Synchronized
    fun bind(service: S) {
        expected = service
        val ticket = ++generation
        worker.execute {
            if (!isExpected(ticket, service)) return@execute
            val dex = preferences(service, DexFeatureCache.REMOTE_GROUP)
            if (!isExpected(ticket, service)) return@execute
            val guard = preferences(service, SystemServerCrashGuard.REMOTE_GROUP)
            synchronized(this) {
                if (!isExpected(ticket, service)) return@execute
                active = Connection(ticket, service, dex, guard)
            }
            if (isExpected(ticket, service)) connected(service)
        }
    }

    @Synchronized
    fun died(service: S) {
        if (service !== expected) return
        expected = null
        val ticket = ++generation
        worker.execute {
            synchronized(this) {
                if (ticket == generation && expected == null) active = null
            }
        }
    }

    @Synchronized
    private fun isExpected(ticket: Long, service: S) = ticket == generation && expected === service
}

/** アプリ側で libxposed API 102 の接続を管理し、接続のたびに DE から再同期する。 */
internal object FrameworkServiceConnection {
    private const val TAG = "VectorBroadcastGuard"
    private val registered = AtomicBoolean(false)
    private val worker = ThreadPoolExecutor(
        1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(),
        { task -> Thread(task, "VBG-ServiceSync").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    @Volatile private var connections: ServiceConnections<XposedService>? = null
    val current get() = connections?.current

    fun register(context: Context) {
        if (!registered.compareAndSet(false, true)) return
        val deContext = (context.applicationContext ?: context).createDeviceProtectedStorageContext()
        val listener = ServiceConnections<XposedService>(
            worker,
            preferences = { service, group ->
                runCatching { service.getRemotePreferences(group) }
                    .onFailure { Log.w(TAG, "SERVICE_PREFS_FAILED group=$group", it) }.getOrNull()
            },
            connected = { service ->
                runCatching {
                    SystemServerCrashGuard.syncResetEpochToRemote(deContext, current?.guard)
                    if (current?.service === service) DexKitProvider.warmupAll(deContext)
                }.onFailure { Log.w(TAG, "SERVICE_SYNC_FAILED", it) }
            },
        )
        connections = listener
        runCatching {
            XposedServiceHelper.registerListener(
                object : XposedServiceHelper.OnServiceListener {
                    override fun onServiceBind(service: XposedService) = listener.bind(service)
                    override fun onServiceDied(service: XposedService) = listener.died(service)
                },
            )
        }.onFailure { error ->
            registered.set(false)
            Log.w(TAG, "SERVICE_REGISTER_FAILED", error)
        }
    }

    fun resetCrashGuard(context: Context): SystemServerCrashGuard.ResetResult? =
        SystemServerCrashGuard.incrementResetEpoch(context, current?.guard)
}
