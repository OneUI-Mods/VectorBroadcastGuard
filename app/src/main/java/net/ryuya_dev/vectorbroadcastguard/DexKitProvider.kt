package net.ryuya_dev.vectorbroadcastguard

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import java.io.File
import java.util.WeakHashMap
import org.luckypray.dexkit.DexKitBridge

/**
 * モジュール自身のアプリプロセス上で services.jar の機能別 DexKit 解析を実行し、
 * DE ストレージの SharedPreferences および RemotePreferences へ永続保存して
 * system_server へ解決結果を返す ContentProvider。
 *
 * 呼び出し元 UID は Process.SYSTEM_UID または自プロセス UID のみを厳格に許可する。
 */
class DexKitProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        enforceCallerAllowed(Binder.getCallingUid(), Process.myUid())
        val ctx = context ?: return null
        return when (method) {
            METHOD_RESOLVE -> {
                val feature = arg?.takeIf { it in ALLOWED_FEATURES } ?: return null
                val resolved = resolveInAppProcess(ctx, feature) ?: return Bundle().apply {
                    putBoolean(KEY_HIT, false)
                }
                val keys = ArrayList<String>(resolved.size)
                val values = ArrayList<String>(resolved.size)
                for ((key, value) in resolved) {
                    keys.add(key)
                    values.add(value)
                }
                Bundle().apply {
                    putBoolean(KEY_HIT, true)
                    putInt(KEY_MODULE_VERSION, BuildConfig.VERSION_CODE)
                    putStringArrayList(KEY_KEYS, keys)
                    putStringArrayList(KEY_VALUES, values)
                }
            }
            METHOD_WARMUP -> {
                val saved = warmupAll(ctx)
                Bundle().apply { putBoolean(KEY_HIT, saved) }
            }
            METHOD_RESET_CRASH_GUARD -> {
                val reset = FrameworkServiceConnection.resetCrashGuard(ctx)
                Bundle().apply {
                    putBoolean(KEY_HIT, reset != null)
                    putBoolean(KEY_REMOTE_SYNCED, reset?.synced == true)
                    if (reset != null) putLong(KEY_RESET_EPOCH, reset.epoch)
                }
            }
            METHOD_GUARD_STATUS -> {
                val epoch = SystemServerCrashGuard.readLocalResetEpoch(ctx)
                Bundle().apply {
                    putBoolean(KEY_HIT, true)
                    putLong(KEY_RESET_EPOCH, epoch)
                    putBoolean(KEY_REMOTE_BOUND, FrameworkServiceConnection.current?.guard != null)
                }
            }
            else -> null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        val URI: Uri by lazy { Uri.parse("content://${BuildConfig.APPLICATION_ID}.dexkit") }
        const val METHOD_RESOLVE = "resolve"
        const val METHOD_WARMUP = "warmup"
        const val METHOD_RESET_CRASH_GUARD = "reset_crash_guard"
        const val METHOD_GUARD_STATUS = "guard_status"
        const val KEY_HIT = "hit"
        const val KEY_MODULE_VERSION = "module_version"
        const val KEY_KEYS = "keys"
        const val KEY_VALUES = "values"
        const val KEY_RESET_EPOCH = "reset_epoch"
        const val KEY_REMOTE_BOUND = "remote_bound"
        const val KEY_REMOTE_SYNCED = "remote_synced"
        private const val PREFS_NAME = "dexkit_feature_cache"
        private val ALLOWED_FEATURES = BroadcastDexResolvers.ALL_FEATURES

        private val scanLock = Any()

        @Volatile private var nativeLoaded = false
        // 失敗後も設定のメモリ上の値は変化し得るため、削除分も含めて次回の再送を保証する。
        private val unsavedKeys = WeakHashMap<SharedPreferences, MutableSet<String>>()

        /** 呼び出し元 UID が system_server またはモジュール自身であることを厳格検証する。 */
        internal fun enforceCallerAllowed(callingUid: Int, myUid: Int) {
            if (callingUid != Process.SYSTEM_UID && callingUid != myUid) {
                throw SecurityException("Unauthorized DexKitProvider caller uid=$callingUid")
            }
        }

        private fun ensureNativeLoadedLocked() {
            if (nativeLoaded) return
            System.loadLibrary("dexkit")
            nativeLoaded = true
        }

        private fun dePrefs(context: Context): SharedPreferences =
            context.createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        /**
         * アプリプロセス内で対象機能を DexKit 解析し、DE ストレージの SharedPreferences と
         * RemotePreferences へ同期 commit() で永続保存する。
         * 一時例外が発生した場合は負キャッシュ（STATE_MISSING）を永続化しない。
         */
        internal fun resolveInAppProcess(context: Context, feature: String): Map<String, String>? {
            val jar = File(DexFeatureCache.SERVICES_JAR).takeIf { it.isFile && it.canRead() }
                ?: return null
            val prefs = dePrefs(context)
            return resolveWithScanner(
                feature = feature,
                jar = jar,
                prefs = prefs,
                remote = { FrameworkServiceConnection.current?.dex },
                scanner = { targetFeature ->
                    ensureNativeLoadedLocked()
                    DexKitBridge.create(jar.path).use { bridge ->
                        bridge.setThreadNum(2)
                        BroadcastDexResolvers.scanFeature(targetFeature, bridge)
                    }
                },
            )
        }

        /**
         * Direct Boot / アプリ起動時に全機能を 1 回のスキャンで事前解決し、
         * DE ストレージおよび RemotePreferences へ同期 commit() する。
         * resolveInAppProcess と共通ロックで排他同期し、一時例外では負キャッシュを保存しない。
         */
        internal fun warmupAll(context: Context): Boolean {
            val jar = File(DexFeatureCache.SERVICES_JAR).takeIf { it.isFile && it.canRead() } ?: return false
            val prefs = dePrefs(context)
            return warmupWithScanner(
                features = ALLOWED_FEATURES,
                jar = jar,
                prefs = prefs,
                remote = { FrameworkServiceConnection.current?.dex },
                batchScanner = { missingFeatures ->
                    ensureNativeLoadedLocked()
                    DexKitBridge.create(jar.path).use { bridge ->
                        bridge.setThreadNum(2)
                        val results = LinkedHashMap<String, Result<Map<String, String>?>>(missingFeatures.size)
                        for (feature in missingFeatures) {
                            results[feature] = runCatching {
                                BroadcastDexResolvers.scanFeature(feature, bridge)
                            }
                        }
                        results
                    }
                },
            )
        }

        internal fun resolveWithScanner(
            feature: String,
            jar: File,
            prefs: SharedPreferences,
            remote: () -> SharedPreferences?,
            scanner: (String) -> Map<String, String>?,
            warnLogger: (String, Throwable?) -> Unit = ::logWarning,
        ): Map<String, String>? {
            val entries = resolveEntries(setOf(feature), jar, prefs, remote, warnLogger) {
                mapOf(feature to runCatching { scanner(feature) })
            }
            return entries[feature]?.takeIf { it.ready }?.bindings
        }

        internal fun warmupWithScanner(
            features: Set<String>,
            jar: File,
            prefs: SharedPreferences,
            remote: () -> SharedPreferences?,
            batchScanner: (List<String>) -> Map<String, Result<Map<String, String>?>>,
            warnLogger: (String, Throwable?) -> Unit = ::logWarning,
        ): Boolean = resolveEntries(features, jar, prefs, remote, warnLogger, batchScanner).size == features.size

        /** 一時的な探索失敗は記録せず、完了した機能だけを保存先ごとにまとめて確定する。 */
        private fun resolveEntries(
            features: Set<String>,
            jar: File,
            prefs: SharedPreferences,
            remote: () -> SharedPreferences?,
            warnLogger: (String, Throwable?) -> Unit,
            scan: (List<String>) -> Map<String, Result<Map<String, String>?>>,
        ): Map<String, DexFeatureCache.CachedEntry> = synchronized(scanLock) {
            val keys = features.associateWith { DexFeatureCache.buildKey(it, jar) }
            val resolved = linkedMapOf<String, DexFeatureCache.CachedEntry>()
            val encoded = linkedMapOf<String, String>()
            for ((feature, key) in keys) {
                val raw = prefs.getString(key, null) ?: continue
                val entry = DexFeatureCache.decode(raw) ?: continue
                resolved[feature] = entry
                encoded[key] = raw
            }
            val missing = features.filterNot(resolved::containsKey)
            if (missing.isNotEmpty()) {
                val results = runCatching { scan(missing) }.getOrElse {
                    warnLogger("DEXKIT_SCAN_FAILED", it)
                    emptyMap()
                }
                for (feature in missing) {
                    val result = results[feature] ?: continue
                    if (result.isFailure) {
                        warnLogger("DEXKIT_SCAN_FAILED feature=$feature", result.exceptionOrNull())
                        continue
                    }
                    val bindings = result.getOrNull().orEmpty()
                    val ready = bindings.isNotEmpty()
                    resolved[feature] = DexFeatureCache.CachedEntry(ready, bindings)
                    encoded[keys.getValue(feature)] = DexFeatureCache.encode(ready, bindings)
                }
            }
            if (encoded.isEmpty()) return@synchronized emptyMap()
            if (missing.isNotEmpty() || unsavedKeys.containsKey(prefs)) {
                if (!saveEntries(prefs, encoded, "LOCAL", warnLogger)) return@synchronized emptyMap()
            }
            // 探索中に切断や再接続が起こり得るので、保存直前に現在の接続を参照する。
            remote()?.let { saveEntries(it, encoded, "REMOTE", warnLogger) }
            resolved
        }

        /** 古いキーがなく値も同一なら Editor の作成と Binder 呼び出しを省く。 */
        private fun saveEntries(
            prefs: SharedPreferences,
            entries: Map<String, String>,
            destination: String,
            warnLogger: (String, Throwable?) -> Unit,
        ): Boolean {
            val dirty = unsavedKeys[prefs]
            val changed = mutableSetOf<String>()
            val result = runCatching {
                val existing = prefs.all
                val features = entries.keys.mapTo(mutableSetOf()) { it.substringBefore('|') }
                val candidates = if (dirty.isNullOrEmpty()) existing.keys else existing.keys + dirty
                val obsolete = candidates.filter {
                    it !in entries && '|' in it && it.substringBefore('|') in features
                }
                val updates = entries.filter { (key, value) -> existing[key] != value || dirty?.contains(key) == true }
                if (updates.isEmpty() && obsolete.isEmpty()) return true
                changed.addAll(obsolete)
                changed.addAll(updates.keys)
                val editor = prefs.edit()
                for (key in obsolete) editor.remove(key)
                for ((key, value) in updates) editor.putString(key, value)
                editor.commit()
            }
            if (result.getOrNull() != true) {
                unsavedKeys.getOrPut(prefs) { mutableSetOf() }.addAll(changed)
                warnLogger("DEXKIT_${destination}_SAVE_FAILED", result.exceptionOrNull())
                return false
            }
            dirty?.removeAll(changed)
            if (dirty?.isEmpty() == true) unsavedKeys.remove(prefs)
            return true
        }
    }
}
