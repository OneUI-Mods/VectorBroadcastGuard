package net.ryuya_dev.vectorbroadcastguard

import android.content.SharedPreferences
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DexFeatureCacheAndProviderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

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
    fun registrationReadsDiskOnlyAndRemoteHitIsPersistedByWorker() {
        val jar = tempFolder.newFile("services.jar")
        val disk = tempFolder.newFile("dexkit.properties")
        val key = DexFeatureCache.buildKey("remote", jar)
        val remote = InMemorySharedPreferences()
        remote.edit().putString(key, "ready\ncontroller=Remote").commit()
        val diskEntry = DexFeatureCache.CachedEntry(true, mapOf("controller" to "Disk"))
        DexFeatureCache.writeDiskToFile(disk, DexFeatureCache.buildKey("disk", jar), diskEntry)
        val entered = CountDownLatch(1)
        val lookupThread = AtomicReference<Thread>()
        val fetches = AtomicInteger()
        val cache = DexFeatureCache.Session(
            remoteProvider = {
                lookupThread.set(Thread.currentThread())
                entered.countDown()
                remote
            },
            fetcher = { fetches.incrementAndGet(); null },
            diskFile = disk,
        )
        assertEquals("Disk", cache.resolve("disk", jar)?.get("controller"))
        assertNull(cache.resolve("remote", jar))
        assertNull(lookupThread.get())
        cache.start()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertTrue(lookupThread.get() !== Thread.currentThread())
        assertTrue(cache.awaitRetire(5_000))
        assertEquals(0, fetches.get())
        assertEquals("Remote", DexFeatureCache.readDiskFromFile(disk, key)?.bindings?.get("controller"))
    }

    @Test
    fun retirementRejectsNewWorkAndWaitsForInFlightDiskWrite() {
        val jar = tempFolder.newFile("services.jar")
        val disk = File(tempFolder.root, "dexkit.properties")
        val key = DexFeatureCache.buildKey("first", jar)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fetched = mutableListOf<String>()
        val cache = DexFeatureCache.Session(
            remoteProvider = { null },
            fetcher = { feature ->
                fetched.add(feature)
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                DexFeatureCache.CachedEntry(true, mapOf("controller" to "First"))
            },
            diskFile = disk,
        )
        try {
            cache.start()
            cache.resolve("first", jar)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            cache.resolve("first", jar)
            cache.resolve("queued", jar)
            assertFalse(cache.awaitRetire(10))
            cache.resolve("late", jar)
            assertFalse(disk.exists())
        } finally {
            release.countDown()
            assertTrue(cache.awaitRetire(5_000))
        }
        cache.start()
        cache.resolve("after", jar)
        assertTrue(cache.awaitRetire(0))
        assertEquals(listOf("first"), fetched)
        assertEquals("First", DexFeatureCache.readDiskFromFile(disk, key)?.bindings?.get("controller"))
        assertFalse(File("${disk.path}.tmp").exists())
    }

    @Test
    fun rollbackBeforeCommitNeverStartsRemoteLookup() {
        val jar = tempFolder.newFile("services.jar")
        val calls = AtomicInteger()
        val cache = DexFeatureCache.Session(
            { calls.incrementAndGet(); null },
            { calls.incrementAndGet(); null },
            tempFolder.newFile("dexkit.properties"),
        )
        cache.resolve("feature", jar)
        assertTrue(cache.awaitRetire())
        cache.start()
        assertEquals(0, calls.get())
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
            remote = { remotePrefs },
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
            remote = { remotePrefs },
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
            remote = { remotePrefs },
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
                    remote = { remotePrefs },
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
                    remote = { remotePrefs },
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

    @Test
    fun warmupBatchesBothStoresAndSkipsIdenticalMirrorsUnlessThereAreObsoleteKeys() {
        val jar = tempFolder.newFile("services.jar")
        val local = InMemorySharedPreferences()
        val remote = InMemorySharedPreferences()
        var scans = 0
        fun warmup() = DexKitProvider.warmupWithScanner(
            BroadcastDexResolvers.ALL_FEATURES, jar, local, { remote },
            batchScanner = { missing ->
                scans++
                missing.associateWith { Result.success(mapOf("name" to it)) }
            },
        )
        assertTrue(warmup())
        assertEquals(1, local.commitCount)
        assertEquals(1, remote.commitCount)
        assertEquals(2, remote.all.size)
        assertTrue(warmup())
        assertEquals(1, local.commitCount)
        assertEquals(1, remote.commitCount)
        val oldKey = "${BroadcastDexResolvers.FEATURE_CONTROLLER}|old"
        remote.edit().putString(oldKey, "obsolete").commit()
        assertTrue(warmup())
        assertEquals(3, remote.commitCount)
        assertFalse(remote.contains(oldKey))
        assertEquals(1, scans)
    }

    @Test
    fun warmupReportsLocalFailureAndRetriesBeforeMirroring() {
        val jar = tempFolder.newFile("services.jar")
        val local = InMemorySharedPreferences()
        val remote = InMemorySharedPreferences()
        fun warmup() = DexKitProvider.warmupWithScanner(
            BroadcastDexResolvers.ALL_FEATURES, jar, local, { remote },
            batchScanner = { missing -> missing.associateWith { Result.success(null) } },
        )
        local.commitSucceeds = false
        assertFalse(warmup())
        assertEquals(0, remote.commitCount)
        local.commitSucceeds = true
        assertTrue(warmup())
        assertEquals(2, local.commitCount)
        assertEquals(1, remote.commitCount)
        assertEquals(2, remote.all.size)
    }

    @Test
    fun failedCommitsCannotBeHiddenByInMemoryCacheHits() {
        val jar = tempFolder.newFile("services.jar")
        val local = InMemorySharedPreferences()
        val remote = InMemorySharedPreferences()
        val warnings = mutableListOf<String>()
        fun resolve() = DexKitProvider.resolveWithScanner(
            "feature", jar, local, { remote },
            scanner = { mapOf("name" to "Class") },
            warnLogger = { message, _ -> warnings.add(message) },
        )
        local.commitSucceeds = false
        assertNull(resolve())
        assertEquals(0, remote.commitCount)
        assertTrue(warnings.contains("DEXKIT_LOCAL_SAVE_FAILED"))
        local.commitSucceeds = true
        remote.commitSucceeds = false
        assertEquals("Class", resolve()?.get("name"))
        assertEquals(2, local.commitCount)
        assertEquals(1, remote.commitCount)
        assertTrue(warnings.contains("DEXKIT_REMOTE_SAVE_FAILED"))
        remote.commitSucceeds = true
        assertEquals("Class", resolve()?.get("name"))
        assertEquals(2, remote.commitCount)
        assertEquals("Class", resolve()?.get("name"))
        assertEquals(2, remote.commitCount)
    }

    /** ユニットテスト用のインメモリ SharedPreferences（commit / apply 呼び出し回数も追跡）。 */
    internal class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        var commitSucceeds = true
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
                // 実際の設定と同様に、永続化に失敗してもメモリ上は更新される。
                flush(isCommit = true)
                return commitSucceeds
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
