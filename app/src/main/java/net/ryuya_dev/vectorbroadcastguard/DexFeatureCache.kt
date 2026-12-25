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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 登録時はメモリとディスクだけを参照し、未解決の機能だけを登録確定後に補う。
 * 非同期の問い合わせと保存が終了するまで次の世代への引き継ぎを禁止する。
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

    private val diskLock = "VectorBroadcastGuard:$CACHE_FILE".intern()

    /** フックの一世代だけで使うワーカー。取り消した登録からは IPC を開始しない。 */
    internal class Session(
        remoteProvider: () -> SharedPreferences?,
        private val fetcher: (String) -> CachedEntry?,
        private val diskFile: File = File(CACHE_FILE),
    ) {
        private val memory = ConcurrentHashMap<String, CachedEntry>()
        private val pending = linkedMapOf<String, String>()
        private val inFlight = ConcurrentHashMap.newKeySet<String>()
        private val remote by lazy { runCatching(remoteProvider).getOrNull() }
        private val worker = ThreadPoolExecutor(
            1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(),
            { task -> Thread(task, "VBG-DexKitAsync").apply { isDaemon = true } },
        ).apply { allowCoreThreadTimeOut(true) }
        private var started = false
        private var stopping = false

        fun resolve(feature: String, jar: File = File(SERVICES_JAR)): Map<String, String>? {
            if (!jar.isFile || !jar.canRead()) return null
            val key = buildKey(feature, jar)
            val entry = memory[key] ?: readDiskFromFile(diskFile, key)
            if (entry != null) {
                memory[key] = entry
                return entry.bindings.takeIf { entry.ready }
            }
            synchronized(this) {
                if (!stopping && !memory.containsKey(key)) {
                    if (started) submit(key, feature) else pending[key] = feature
                }
            }
            return null
        }

        @Synchronized
        fun start() {
            if (stopping || started) return
            started = true
            for ((key, feature) in pending) submit(key, feature)
            pending.clear()
        }

        private fun submit(key: String, feature: String) {
            if (!inFlight.add(key)) return
            try {
                worker.execute {
                    try {
                        synchronized(this) {
                            if (stopping) return@execute
                        }
                        val cached = runCatching { remote?.getString(key, null)?.let(::decode) }.getOrNull()
                        val entry = cached ?: fetcher(feature) ?: return@execute
                        memory[key] = entry
                        writeDiskToFile(diskFile, key, entry)
                    } catch (error: Throwable) {
                        logWarning("DEXKIT_ASYNC_FAILED feature=$feature", error)
                    } finally {
                        inFlight.remove(key)
                    }
                }
            } catch (error: Throwable) {
                inFlight.remove(key)
                logWarning("DEXKIT_ASYNC_SCHEDULE_FAILED feature=$feature", error)
            }
        }

        /** 投入を閉じて待機列を破棄し、実行中の IPC やファイル置換は割り込まずに待つ。 */
        fun awaitRetire(timeoutMs: Long = 500L): Boolean {
            synchronized(this) {
                stopping = true
                pending.clear()
                worker.shutdown()
            }
            return try {
                worker.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
    }

    fun session(context: Context, remoteProvider: () -> SharedPreferences?): Session =
        Session(remoteProvider, { feature -> callProviderUnstable(context, feature) })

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
     * acquireUnstableContentProviderClient を用いて DexKitProvider へ非同期 IPC 問い合わせを行う。
     * モジュール更新時に Provider が終了しても system_server が道連れ終了しないようにする。
     */
    private fun callProviderUnstable(context: Context, feature: String): CachedEntry? = runCatching {
        val client = context.contentResolver.acquireUnstableContentProviderClient(DexKitProvider.URI)
            ?: return@runCatching null
        val reply = client.use { it.call(DexKitProvider.METHOD_RESOLVE, feature, null) }
            ?: return@runCatching null
        // アプリだけ先に更新された場合、別の版の結果を現世代のキーへ保存しない。
        if (reply.getInt(DexKitProvider.KEY_MODULE_VERSION) != BuildConfig.VERSION_CODE) return@runCatching null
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

    internal fun readDiskFromFile(
        file: File,
        key: String,
        warnLogger: (String, Throwable?) -> Unit = ::logWarning,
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
        warnLogger: (String, Throwable?) -> Unit = ::logWarning,
    ) = synchronized(diskLock) {
        val temp = File("${file.path}.tmp")
        try {
            file.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            val props = Properties()
            if (file.isFile && file.canRead()) {
                runCatching { FileInputStream(file).use { props.load(it) } }
                    .onFailure { warnLogger("DEXKIT_CACHE_READ_FAILED path=${file.path}", it) }
            }
            val prefix = key.substringBefore('|') + "|"
            props.stringPropertyNames().filter { it != key && it.startsWith(prefix) }.forEach {
                props.remove(it)
            }
            if (props.size >= MAX_STORED_ENTRIES) props.clear()
            props.setProperty(key, encode(entry.ready, entry.bindings))
            FileOutputStream(temp).use { out ->
                props.store(out, null)
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(file)) {
                temp.delete()
                warnLogger("DEXKIT_CACHE_RENAME_FAILED path=${file.path}", null)
            }
        } catch (error: Throwable) {
            runCatching { temp.delete() }.onFailure { error.addSuppressed(it) }
            warnLogger("DEXKIT_CACHE_WRITE_FAILED path=${file.path}", error)
        }
    }

    internal fun encode(ready: Boolean, bindings: Map<String, String>): String = buildString {
        append(if (ready) STATE_READY else STATE_MISSING)
        for ((key, value) in bindings) append('\n').append(key).append('=').append(value)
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
}
