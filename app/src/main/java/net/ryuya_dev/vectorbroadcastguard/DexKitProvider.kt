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
import android.util.Log
import java.io.File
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
                for ((k, v) in resolved) {
                    keys.add(k)
                    values.add(v)
                }
                Bundle().apply {
                    putBoolean(KEY_HIT, true)
                    putStringArrayList(KEY_KEYS, keys)
                    putStringArrayList(KEY_VALUES, values)
                }
            }
            METHOD_WARMUP -> {
                warmupAll(ctx)
                Bundle().apply { putBoolean(KEY_HIT, true) }
            }
            METHOD_RESET_CRASH_GUARD -> {
                val epoch = FrameworkServiceConnection.resetCrashGuard(ctx)
                Bundle().apply {
                    putBoolean(KEY_HIT, true)
                    putLong(KEY_RESET_EPOCH, epoch)
                }
            }
            METHOD_GUARD_STATUS -> {
                val epoch = SystemServerCrashGuard.readLocalResetEpoch(ctx)
                Bundle().apply {
                    putBoolean(KEY_HIT, true)
                    putLong(KEY_RESET_EPOCH, epoch)
                    putBoolean(KEY_REMOTE_BOUND, FrameworkServiceConnection.guardRemotePrefs != null)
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
        private const val TAG = "VectorBroadcastGuard"
        val URI: Uri by lazy { Uri.parse("content://${BuildConfig.APPLICATION_ID}.dexkit") }
        const val METHOD_RESOLVE = "resolve"
        const val METHOD_WARMUP = "warmup"
        const val METHOD_RESET_CRASH_GUARD = "reset_crash_guard"
        const val METHOD_GUARD_STATUS = "guard_status"
        const val KEY_HIT = "hit"
        const val KEY_KEYS = "keys"
        const val KEY_VALUES = "values"
        const val KEY_RESET_EPOCH = "reset_epoch"
        const val KEY_REMOTE_BOUND = "remote_bound"
        private const val PREFS_NAME = "dexkit_feature_cache"
        private val ALLOWED_FEATURES = BroadcastDexResolvers.ALL_FEATURES

        private val scanLock = Any()

        @Volatile private var nativeLoaded = false
        @Volatile internal var remoteCache: SharedPreferences? = null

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
                remote = remoteCache,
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
        internal fun warmupAll(context: Context) {
            val jar = File(DexFeatureCache.SERVICES_JAR).takeIf { it.isFile && it.canRead() } ?: return
            val prefs = dePrefs(context)
            warmupWithScanner(
                features = ALLOWED_FEATURES,
                jar = jar,
                prefs = prefs,
                remote = remoteCache,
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

        /** ユニットテスト用にスキャナ・Prefs を差し替え可能な単一機能解決ロジック。 */
        internal fun resolveWithScanner(
            feature: String,
            jar: File,
            prefs: SharedPreferences,
            remote: SharedPreferences?,
            scanner: (String) -> Map<String, String>?,
            warnLogger: (String, Throwable?) -> Unit = ::defaultWarnLog,
        ): Map<String, String>? = synchronized(scanLock) {
            val key = DexFeatureCache.buildKey(feature, jar)
            prefs.getString(key, null)?.let { raw ->
                DexFeatureCache.decode(raw)?.let { entry ->
                    mirrorToRemote(remote, key, raw, warnLogger)
                    return@synchronized entry.bindings.takeIf { entry.ready }
                }
            }

            val scanResult = runCatching { scanner(feature) }
            if (scanResult.isFailure) {
                warnLogger("DEXKIT_PROVIDER_FAILED feature=$feature", scanResult.exceptionOrNull())
                return@synchronized null
            }

            val found = scanResult.getOrNull().orEmpty()
            val encoded = DexFeatureCache.encode(found.isNotEmpty(), found)
            saveEntry(prefs, key, encoded)
            mirrorToRemote(remote, key, encoded, warnLogger)
            runCatching { Log.i(TAG, "DEXKIT_RESOLVED feature=$feature bindings=${found.size}") }
            found.takeIf { it.isNotEmpty() }
        }

        /** ユニットテスト用にスキャナ・Prefs を差し替え可能な一括ウォームアップロジック。 */
        internal fun warmupWithScanner(
            features: Set<String>,
            jar: File,
            prefs: SharedPreferences,
            remote: SharedPreferences?,
            batchScanner: (List<String>) -> Map<String, Result<Map<String, String>?>>,
            warnLogger: (String, Throwable?) -> Unit = ::defaultWarnLog,
        ) = synchronized(scanLock) {
            val missing = features.filter { feature ->
                val key = DexFeatureCache.buildKey(feature, jar)
                val cached = prefs.getString(key, null)
                if (cached != null) {
                    mirrorToRemote(remote, key, cached, warnLogger)
                    false
                } else {
                    true
                }
            }
            if (missing.isEmpty()) return@synchronized

            val batchResult = runCatching { batchScanner(missing) }
            if (batchResult.isFailure) {
                warnLogger("DEXKIT_WARMUP_FAILED", batchResult.exceptionOrNull())
                return@synchronized
            }

            for ((feature, featureResult) in batchResult.getOrThrow()) {
                if (featureResult.isFailure) {
                    warnLogger("DEXKIT_WARMUP_FEATURE_FAILED feature=$feature", featureResult.exceptionOrNull())
                    continue
                }
                val found = featureResult.getOrNull().orEmpty()
                val key = DexFeatureCache.buildKey(feature, jar)
                val encoded = DexFeatureCache.encode(found.isNotEmpty(), found)
                saveEntry(prefs, key, encoded)
                mirrorToRemote(remote, key, encoded, warnLogger)
                runCatching { Log.i(TAG, "DEXKIT_WARMUP feature=$feature bindings=${found.size}") }
            }
        }

        internal fun saveEntry(prefs: SharedPreferences, key: String, encoded: String) {
            val edit = prefs.edit()
            val prefix = key.substringBefore('|') + "|"
            for (existing in prefs.all.keys) {
                if (existing != key && existing.startsWith(prefix)) edit.remove(existing)
            }
            edit.putString(key, encoded).commit()
        }

        private fun mirrorToRemote(
            remote: SharedPreferences?,
            key: String,
            encoded: String,
            warnLogger: (String, Throwable?) -> Unit,
        ) {
            if (remote == null) return
            runCatching { saveEntry(remote, key, encoded) }.onFailure { error ->
                warnLogger("DEXKIT_REMOTE_MIRROR_FAILED key=$key", error)
            }
        }

        private fun defaultWarnLog(message: String, error: Throwable?) {
            runCatching {
                if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
            }
        }
    }
}
