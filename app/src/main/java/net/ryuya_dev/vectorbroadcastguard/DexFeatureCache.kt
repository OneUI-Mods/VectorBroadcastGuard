package net.ryuya_dev.vectorbroadcastguard

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * system_server 側で機能別 DexKit 解決結果を取得・永続キャッシュするヘルパー。
 *
 * system_server の登録スレッドではメモリ → RemotePreferences → /data/system ディスクキャッシュの
 * 同期参照のみを行い、キャッシュミス時はバックグラウンド専用ワーカーから
 * acquireUnstableContentProviderClient 経由で非同期に IPC 解決・ディスク保存する。
 */
internal object DexFeatureCache {
    private const val TAG = "VectorBroadcastGuard"
    const val SERVICES_JAR = "/system/framework/services.jar"
    const val REMOTE_GROUP = "dexkit_cache"
    const val SCHEMA_VERSION = 2
    private const val CACHE_FILE = "/data/system/vectorbroadcastguard_dexkit.properties"
    private const val STATE_READY = "ready"
    private const val STATE_MISSING = "missing"
    private const val MAX_STORED_ENTRIES = 32

    internal data class CachedEntry(val ready: Boolean, val bindings: Map<String, String>)

    private val memory = ConcurrentHashMap<String, CachedEntry>()
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()
    private val diskLock = Any()

    @Volatile private var systemContext: Context? = null
    @Volatile private var remotePrefs: SharedPreferences? = null

    private val asyncWorker: ThreadPoolExecutor by lazy {
        ThreadPoolExecutor(
            1,
            1,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            { task -> Thread(task, "VBG-DexKitAsync").apply { isDaemon = true } },
        ).apply { allowCoreThreadTimeOut(true) }
    }

    /** system_server 側の Context と読み取り専用 RemotePreferences を設定する。 */
    fun configure(context: Context?, remote: SharedPreferences?) {
        if (context != null) systemContext = context
        remotePrefs = remote
    }

    /**
     * スキーマ版・モジュール版・Build.FINGERPRINT・対象 JAR メタデータを含むキャッシュキーを生成する。
     */
    internal fun buildKey(
        feature: String,
        jar: File,
        schemaVersion: Int = SCHEMA_VERSION,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        fingerprint: String = safeFingerprint(),
    ): String = "$feature|s$schemaVersion|v$moduleVersion|$fingerprint|${jar.length()}|${jar.lastModified()}|${jar.path}"

    /**
     * 同期キャッシュ（メモリ → RemotePreferences → ディスク）のみを参照してバインディングを取得する。
     * キャッシュミス時は同期 IPC を行わず、バックグラウンドワーカーへ非同期解決を予約して null を返す。
     */
    fun resolve(feature: String, jarPath: String = SERVICES_JAR): Map<String, String>? {
        val jar = File(jarPath).takeIf { it.isFile && it.canRead() } ?: return null
        val key = buildKey(feature, jar)
        return resolveInternal(
            feature = feature,
            key = key,
            remoteReader = ::readRemote,
            diskReader = { readDiskFromFile(File(CACHE_FILE), it) },
            asyncDispatcher = { f, k -> scheduleAsyncResolve(f, k) },
        )
    }

    /** ユニットテスト用に参照先・非同期ディスパッチャを差し替え可能な内部解決処理。 */
    internal fun resolveInternal(
        feature: String,
        key: String,
        remoteReader: (String) -> CachedEntry?,
        diskReader: (String) -> CachedEntry?,
        asyncDispatcher: (String, String) -> Unit,
    ): Map<String, String>? {
        memory[key]?.let { cached ->
            return cached.bindings.takeIf { cached.ready }
        }
        remoteReader(key)?.let { entry ->
            memory[key] = entry
            return entry.bindings.takeIf { entry.ready }
        }
        diskReader(key)?.let { entry ->
            memory[key] = entry
            return entry.bindings.takeIf { entry.ready }
        }
        asyncDispatcher(feature, key)
        return null
    }

    private fun readRemote(key: String): CachedEntry? {
        val raw = runCatching { remotePrefs?.getString(key, null) }.getOrNull() ?: return null
        return decode(raw)
    }

    /** キャッシュミス時の非同期 IPC 解決を専用バックグラウンドワーカーへ重複なく投入する。 */
    private fun scheduleAsyncResolve(
        feature: String,
        key: String,
        executor: Executor = asyncWorker,
        fetcher: (String) -> CachedEntry? = ::callProviderUnstable,
        diskFile: File = File(CACHE_FILE),
    ) {
        if (!inFlightKeys.add(key)) return
        runCatching {
            executor.execute {
                try {
                    val entry = fetcher(feature) ?: return@execute
                    memory[key] = entry
                    writeDiskToFile(diskFile, key, entry)
                } finally {
                    inFlightKeys.remove(key)
                }
            }
        }.onFailure { error ->
            inFlightKeys.remove(key)
            defaultWarnLog("DEXKIT_ASYNC_SCHEDULE_FAILED feature=$feature", error)
        }
    }

    /** テスト用に非同期解決パイプラインを直接検証するための内部ヘルパー。 */
    internal fun scheduleAsyncResolveForTest(
        feature: String,
        key: String,
        executor: Executor,
        fetcher: (String) -> CachedEntry?,
        diskFile: File,
    ) = scheduleAsyncResolve(feature, key, executor, fetcher, diskFile)

    /**
     * acquireUnstableContentProviderClient を用いて DexKitProvider へ非同期 IPC 問い合わせを行う。
     * モジュール更新時に Provider が終了しても system_server が道連れ終了しないようにする。
     */
    private fun callProviderUnstable(feature: String): CachedEntry? = runCatching {
        val context = systemContext ?: resolveSystemContext() ?: return@runCatching null
        val client = context.contentResolver.acquireUnstableContentProviderClient(DexKitProvider.URI)
            ?: return@runCatching null
        val reply = try {
            client.call(DexKitProvider.METHOD_RESOLVE, feature, null)
        } finally {
            runCatching { client.close() }
        } ?: return@runCatching null

        if (!reply.getBoolean(DexKitProvider.KEY_HIT, false)) return@runCatching null
        val keys = reply.getStringArrayList(DexKitProvider.KEY_KEYS).orEmpty()
        val values = reply.getStringArrayList(DexKitProvider.KEY_VALUES).orEmpty()
        if (keys.size != values.size || keys.isEmpty()) return@runCatching null
        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) map[keys[i]] = values[i]
        Log.i(TAG, "DEXKIT_IPC_RESOLVED feature=$feature bindings=${map.size}")
        CachedEntry(ready = true, bindings = map)
    }.onFailure { error ->
        Log.d(TAG, "DEXKIT_IPC_DEFERRED feature=$feature ${error.javaClass.simpleName}: ${error.message}")
    }.getOrNull()

    private fun resolveSystemContext(): Context? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        val current = activityThread.getDeclaredMethod("currentActivityThread").invoke(null)
            ?: return@runCatching null
        activityThread.getDeclaredMethod("getSystemContext").invoke(current) as? Context
    }.getOrNull()

    internal fun readDiskFromFile(
        file: File,
        key: String,
        warnLogger: (String, Throwable?) -> Unit = ::defaultWarnLog,
    ): CachedEntry? = synchronized(diskLock) {
        if (!file.isFile || !file.canRead()) return@synchronized null
        try {
            val props = Properties()
            FileInputStream(file).use { props.load(it) }
            val raw = props.getProperty(key) ?: return@synchronized null
            decode(raw)
        } catch (error: Throwable) {
            warnLogger("DEXKIT_CACHE_READ_FAILED path=${file.path}", error)
            null
        }
    }

    /** 一時ファイル＋fd.sync()＋原子リネームでディスクキャッシュを安全に永続化する。 */
    internal fun writeDiskToFile(
        file: File,
        key: String,
        entry: CachedEntry,
        warnLogger: (String, Throwable?) -> Unit = ::defaultWarnLog,
    ) = synchronized(diskLock) {
        val temp = File("${file.path}.tmp")
        try {
            file.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            val props = Properties()
            if (file.isFile && file.canRead()) {
                runCatching { FileInputStream(file).use { props.load(it) } }
            }
            val prefix = key.substringBefore('|') + "|"
            props.stringPropertyNames().filter { it != key && it.startsWith(prefix) }.forEach {
                props.remove(it)
            }
            if (props.size >= MAX_STORED_ENTRIES) props.clear()
            props.setProperty(key, encode(entry.ready, entry.bindings))
            FileOutputStream(temp).use { out ->
                props.store(out, "VectorBroadcastGuard DexKit Cache")
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(file)) {
                temp.delete()
                warnLogger("DEXKIT_CACHE_RENAME_FAILED path=${file.path}", null)
            }
        } catch (error: Throwable) {
            runCatching { temp.delete() }
            warnLogger("DEXKIT_CACHE_WRITE_FAILED path=${file.path}", error)
        }
    }

    internal fun clearMemoryForTest() {
        memory.clear()
        inFlightKeys.clear()
    }

    internal fun encode(ready: Boolean, bindings: Map<String, String>): String = buildString {
        append(if (ready) STATE_READY else STATE_MISSING)
        for ((k, v) in bindings) append('\n').append(k).append('=').append(v)
    }

    internal fun decode(raw: String): CachedEntry? {
        val lines = raw.split('\n')
        val state = lines.firstOrNull()?.takeIf { it == STATE_READY || it == STATE_MISSING } ?: return null
        val bindings = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            bindings[line.substring(0, sep)] = line.substring(sep + 1)
        }
        return CachedEntry(ready = state == STATE_READY, bindings = bindings)
    }

    internal fun safeFingerprint(): String =
        runCatching { Build.FINGERPRINT }.getOrNull().orEmpty().ifBlank { "unknown" }

    private fun defaultWarnLog(message: String, error: Throwable?) {
        runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }
}
