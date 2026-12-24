package net.ryuya_dev.vectorbroadcastguard

import android.content.SharedPreferences
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DexFeatureCacheAndProviderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        DexFeatureCache.clearMemoryForTest()
    }

    @Test
    fun buildKeyIncludesSchemaVersionModuleVersionAndFingerprint() {
        val jar = tempFolder.newFile("services.jar").apply { writeText("dex") }
        val base = DexFeatureCache.buildKey(
            feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
            jar = jar,
            schemaVersion = DexFeatureCache.SCHEMA_VERSION,
            moduleVersion = 17,
            fingerprint = "samsung/dm3q/17",
        )
        val diffSchema = DexFeatureCache.buildKey(
            feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
            jar = jar,
            schemaVersion = DexFeatureCache.SCHEMA_VERSION + 1,
            moduleVersion = 17,
            fingerprint = "samsung/dm3q/17",
        )
        val diffFingerprint = DexFeatureCache.buildKey(
            feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
            jar = jar,
            schemaVersion = DexFeatureCache.SCHEMA_VERSION,
            moduleVersion = 17,
            fingerprint = "samsung/dm3q/17-ota",
        )
        val diffModule = DexFeatureCache.buildKey(
            feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
            jar = jar,
            schemaVersion = DexFeatureCache.SCHEMA_VERSION,
            moduleVersion = 18,
            fingerprint = "samsung/dm3q/17",
        )

        assertTrue(base.contains("|s${DexFeatureCache.SCHEMA_VERSION}|"))
        assertTrue(base.contains("|samsung/dm3q/17|"))
        assertNotEquals(base, diffSchema)
        assertNotEquals(base, diffFingerprint)
        assertNotEquals(base, diffModule)
    }

    @Test
    fun resolveUsesSyncCachesOnlyAndDispatchesAsyncOnMiss() {
        val dispatched = mutableListOf<Pair<String, String>>()
        val miss = DexFeatureCache.resolveInternal(
            feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
            key = "broadcast_controller|s2|v17|fp|1|1|/jar",
            remoteReader = { null },
            diskReader = { null },
            asyncDispatcher = { feature, key -> dispatched.add(feature to key) },
        )
        assertNull(miss)
        assertEquals(1, dispatched.size)

        // RemotePreferences にヒットすればディスクや非同期 IPC を呼ばずに返す。
        var diskCalled = false
        val remoteHit = DexFeatureCache.resolveInternal(
            feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
            key = "broadcast_controller|s2|v17|fp|2|2|/jar",
            remoteReader = {
                DexFeatureCache.CachedEntry(
                    ready = true,
                    bindings = mapOf("controller" to "com.android.server.am.BroadcastController"),
                )
            },
            diskReader = {
                diskCalled = true
                null
            },
            asyncDispatcher = { _, _ -> fail("ヒット時に非同期 IPC を起動してはならない") },
        )
        assertFalse(diskCalled)
        assertEquals("com.android.server.am.BroadcastController", remoteHit?.get("controller"))
    }

    @Test
    fun asyncResolveWritesDiskAtomicallyAndDeduplicatesInFlightKey() {
        val cacheFile = File(tempFolder.root, "dexkit.properties")
        val key = "broadcast_controller|s2|v17|fp|10|20|/jar"
        val fetchCount = AtomicInteger(0)
        val gate = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val done = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val executor = Executor { task ->
                pool.execute {
                    task.run()
                    done.countDown()
                }
            }
            val fetcher: (String) -> DexFeatureCache.CachedEntry? = {
                fetchCount.incrementAndGet()
                entered.countDown()
                gate.await(5, TimeUnit.SECONDS)
                DexFeatureCache.CachedEntry(
                    ready = true,
                    bindings = mapOf("controller" to "com.android.server.am.BroadcastController"),
                )
            }
            DexFeatureCache.scheduleAsyncResolveForTest(
                feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
                key = key,
                executor = executor,
                fetcher = fetcher,
                diskFile = cacheFile,
            )
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            // 同一キー実行中は重複投入されない。
            DexFeatureCache.scheduleAsyncResolveForTest(
                feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
                key = key,
                executor = executor,
                fetcher = fetcher,
                diskFile = cacheFile,
            )
            gate.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(1, fetchCount.get())

            val onDisk = DexFeatureCache.readDiskFromFile(cacheFile, key)
            assertNotNull(onDisk)
            assertTrue(onDisk!!.ready)
            assertEquals("com.android.server.am.BroadcastController", onDisk.bindings["controller"])
            assertFalse(File("${cacheFile.path}.tmp").exists())
        } finally {
            gate.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun diskWriteReplacesOldEntriesForSameFeature() {
        val cacheFile = File(tempFolder.root, "dexkit.properties")
        val oldKey = "broadcast_controller|s1|v16|fp-old|1|1|/jar"
        val newKey = "broadcast_controller|s2|v17|fp-new|2|2|/jar"
        DexFeatureCache.writeDiskToFile(
            cacheFile,
            oldKey,
            DexFeatureCache.CachedEntry(true, mapOf("controller" to "old.Class")),
        )
        DexFeatureCache.writeDiskToFile(
            cacheFile,
            newKey,
            DexFeatureCache.CachedEntry(true, mapOf("controller" to "new.Class")),
        )

        assertNull(DexFeatureCache.readDiskFromFile(cacheFile, oldKey))
        assertEquals("new.Class", DexFeatureCache.readDiskFromFile(cacheFile, newKey)?.bindings?.get("controller"))
    }

    @Test
    fun enforceCallerAllowedPermitsSystemAndSelfOnly() {
        // Process.SYSTEM_UID (=1000) と自プロセス UID のみ許可する。
        DexKitProvider.enforceCallerAllowed(callingUid = 1000, myUid = 10250)
        DexKitProvider.enforceCallerAllowed(callingUid = 10250, myUid = 10250)

        for (unauthorizedUid in listOf(0, 2000, 10001, 10251, 1010250)) {
            try {
                DexKitProvider.enforceCallerAllowed(callingUid = unauthorizedUid, myUid = 10250)
                fail("未認可 UID=$unauthorizedUid が許可された")
            } catch (_: SecurityException) {
                // 期待通り拒否
            }
        }
    }

    @Test
    fun transientScanExceptionDoesNotPersistNegativeCache() {
        val jar = tempFolder.newFile("services.jar").apply { writeText("dex") }
        val localPrefs = InMemorySharedPreferences()
        val remotePrefs = InMemorySharedPreferences()

        // 一時例外ではローカル・リモートともに STATE_MISSING を保存しない。
        val failed = DexKitProvider.resolveWithScanner(
            feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
            jar = jar,
            prefs = localPrefs,
            remote = remotePrefs,
            scanner = { throw UnsatisfiedLinkError("libdexkit missing") },
            warnLogger = { _, _ -> },
        )
        assertNull(failed)
        assertTrue(localPrefs.all.isEmpty())
        assertTrue(remotePrefs.all.isEmpty())
        assertEquals(0, localPrefs.commitCount)

        // 次回の正常スキャンで成功結果が commit() で永続化される。
        val resolved = DexKitProvider.resolveWithScanner(
            feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
            jar = jar,
            prefs = localPrefs,
            remote = remotePrefs,
            scanner = { mapOf("controller" to "com.android.server.am.BroadcastController") },
            warnLogger = { _, _ -> },
        )
        assertEquals("com.android.server.am.BroadcastController", resolved?.get("controller"))
        assertEquals(1, localPrefs.commitCount)
        assertEquals(1, remotePrefs.commitCount)
        assertEquals(0, localPrefs.applyCount)
        assertEquals(0, remotePrefs.applyCount)
    }

    @Test
    fun warmupAndResolveAreSerializedAndConsistentOnMissingAndTransientError() {
        val jar = tempFolder.newFile("services.jar").apply { writeText("dex") }
        val localPrefs = InMemorySharedPreferences()
        val remotePrefs = InMemorySharedPreferences()

        // warmup 中に 1 機能は一時例外、もう 1 機能は構造不一致(null)の場合の挙動を確認する。
        DexKitProvider.warmupWithScanner(
            features = BroadcastDexResolvers.ALL_FEATURES,
            jar = jar,
            prefs = localPrefs,
            remote = remotePrefs,
            batchScanner = { missing ->
                mapOf(
                    BroadcastDexResolvers.FEATURE_CONTROLLER to Result.failure(RuntimeException("io glitch")),
                    BroadcastDexResolvers.FEATURE_RETIREMENT to Result.success(null),
                ).filterKeys { it in missing }
            },
            warnLogger = { _, _ -> },
        )

        val controllerKey = DexFeatureCache.buildKey(BroadcastDexResolvers.FEATURE_CONTROLLER, jar)
        val retirementKey = DexFeatureCache.buildKey(BroadcastDexResolvers.FEATURE_RETIREMENT, jar)

        // 一時例外の controller は負キャッシュ未保存、正常不一致の retirement は STATE_MISSING 保存。
        assertNull(localPrefs.getString(controllerKey, null))
        assertEquals("missing", localPrefs.getString(retirementKey, null))
        assertEquals("missing", remotePrefs.getString(retirementKey, null))
        assertEquals(0, localPrefs.applyCount)
        assertEquals(1, localPrefs.commitCount)

        // 共通ロックによる排他同期を確認する（warmup 実行中に resolve が並行突入しない）。
        val activeScans = AtomicInteger(0)
        val overlapDetected = AtomicInteger(0)
        val warmupEntered = CountDownLatch(1)
        val releaseWarmup = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val f1 = pool.submit {
                DexKitProvider.warmupWithScanner(
                    features = setOf(BroadcastDexResolvers.FEATURE_CONTROLLER),
                    jar = jar,
                    prefs = localPrefs,
                    remote = remotePrefs,
                    batchScanner = {
                        if (activeScans.incrementAndGet() > 1) overlapDetected.incrementAndGet()
                        warmupEntered.countDown()
                        releaseWarmup.await(5, TimeUnit.SECONDS)
                        activeScans.decrementAndGet()
                        mapOf(
                            BroadcastDexResolvers.FEATURE_CONTROLLER to Result.success(
                                mapOf("controller" to "com.android.server.am.BroadcastController"),
                            ),
                        )
                    },
                    warnLogger = { _, _ -> },
                )
            }
            assertTrue(warmupEntered.await(5, TimeUnit.SECONDS))
            val f2 = pool.submit<Map<String, String>?> {
                DexKitProvider.resolveWithScanner(
                    feature = BroadcastDexResolvers.FEATURE_CONTROLLER,
                    jar = jar,
                    prefs = localPrefs,
                    remote = remotePrefs,
                    scanner = {
                        if (activeScans.incrementAndGet() > 1) overlapDetected.incrementAndGet()
                        activeScans.decrementAndGet()
                        fail("warmup 完了後のキャッシュヒットにより再スキャンされない想定")
                        null
                    },
                    warnLogger = { _, _ -> },
                )
            }
            Thread.sleep(50)
            releaseWarmup.countDown()
            f1.get(5, TimeUnit.SECONDS)
            val result = f2.get(5, TimeUnit.SECONDS)
            assertEquals(0, overlapDetected.get())
            assertEquals("com.android.server.am.BroadcastController", result?.get("controller"))
        } finally {
            releaseWarmup.countDown()
            pool.shutdownNow()
        }
    }

    /** ユニットテスト用のインメモリ SharedPreferences（commit / apply 呼び出し回数も追跡）。 */
    internal class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        var commitCount: Int = 0
            private set
        var applyCount: Int = 0
            private set

        @Synchronized
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        @Synchronized
        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue

        @Synchronized
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            @Suppress("UNCHECKED_CAST")
            return (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        }

        @Synchronized
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue

        @Synchronized
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue

        @Synchronized
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue

        @Synchronized
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue

        @Synchronized
        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply {
                if (key != null) updates[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) updates[key] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int) = apply {
                if (key != null) updates[key] = value
            }

            override fun putLong(key: String?, value: Long) = apply {
                if (key != null) updates[key] = value
            }

            override fun putFloat(key: String?, value: Float) = apply {
                if (key != null) updates[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean) = apply {
                if (key != null) updates[key] = value
            }

            override fun remove(key: String?) = apply {
                if (key != null) removals.add(key)
            }

            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                flush(isCommit = true)
                return true
            }

            override fun apply() {
                flush(isCommit = false)
            }

            private fun flush(isCommit: Boolean) = synchronized(this@InMemorySharedPreferences) {
                if (clearAll) data.clear()
                for (k in removals) data.remove(k)
                for ((k, v) in updates) {
                    if (v == null) data.remove(k) else data[k] = v
                }
                if (isCommit) commitCount++ else applyCount++
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
