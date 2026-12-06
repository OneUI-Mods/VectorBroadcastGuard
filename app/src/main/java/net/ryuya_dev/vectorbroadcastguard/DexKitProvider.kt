package net.ryuya_dev.vectorbroadcastguard

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import java.io.File
import org.luckypray.dexkit.DexKitBridge

/**
 * モジュール自身のアプリプロセス上で services.jar の機能別 DexKit 解析を実行し、
 * 永続キャッシュ付きで system_server へ解決結果を返す ContentProvider。
 */
class DexKitProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        if (method != METHOD_RESOLVE) return null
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
        return Bundle().apply {
            putBoolean(KEY_HIT, true)
            putStringArrayList(KEY_KEYS, keys)
            putStringArrayList(KEY_VALUES, values)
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
        val URI: Uri = Uri.parse("content://${BuildConfig.APPLICATION_ID}.dexkit")
        const val METHOD_RESOLVE = "resolve"
        const val KEY_HIT = "hit"
        const val KEY_KEYS = "keys"
        const val KEY_VALUES = "values"
        private const val PREFS_NAME = "dexkit_feature_cache"
        private val ALLOWED_FEATURES = setOf(
            BroadcastDexResolvers.FEATURE_CONTROLLER,
            BroadcastDexResolvers.FEATURE_RETIREMENT,
        )

        @Volatile private var nativeLoaded = false

        @Synchronized
        private fun ensureNativeLoaded() {
            if (nativeLoaded) return
            System.loadLibrary("dexkit")
            nativeLoaded = true
        }

        /** アプリプロセス内で対象機能を DexKit 解析し SharedPreferences に永続保存する。 */
        @Synchronized
        internal fun resolveInAppProcess(context: Context, feature: String): Map<String, String>? {
            val jar = File(DexFeatureCache.SERVICES_JAR).takeIf { it.isFile && it.canRead() }
                ?: return null
            val key = DexFeatureCache.buildKey(feature, jar)
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.getString(key, null)?.let { raw ->
                DexFeatureCache.decode(raw)?.let { entry ->
                    return entry.bindings.takeIf { entry.ready }
                }
            }

            val found = runCatching {
                ensureNativeLoaded()
                DexKitBridge.create(jar.path).use { bridge ->
                    bridge.setThreadNum(2)
                    BroadcastDexResolvers.scanFeature(feature, bridge)
                }
            }.onFailure { error ->
                Log.w(TAG, "DEXKIT_PROVIDER_FAILED feature=$feature ${error.javaClass.simpleName}: ${error.message}")
            }.getOrNull() ?: return null

            val encoded = DexFeatureCache.encode(found.isNotEmpty(), found)
            val edit = prefs.edit()
            val prefix = "$feature|"
            for (existing in prefs.all.keys) {
                if (existing != key && existing.startsWith(prefix)) edit.remove(existing)
            }
            edit.putString(key, encoded).apply()
            Log.i(TAG, "DEXKIT_RESOLVED feature=$feature bindings=${found.size}")
            return found.takeIf { it.isNotEmpty() }
        }
    }
}
