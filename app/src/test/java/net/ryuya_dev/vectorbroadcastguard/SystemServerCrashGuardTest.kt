package net.ryuya_dev.vectorbroadcastguard

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
import net.ryuya_dev.vectorbroadcastguard.DexFeatureCacheAndProviderTest.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SystemServerCrashGuardTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun blocksAfterThreeConsecutiveIncompleteBootsWithinWindow() {
        val stateFile = File(tempFolder.root, "crash_guard.properties")
        var now = 1_000L
        val warnings = mutableListOf<String>()
        val guard = SystemServerCrashGuard(
            stateFile = stateFile,
            moduleVersion = 17,
            fingerprint = "fp-1",
            clock = { now },
            warnLogger = { msg, _ -> warnings.add(msg) },
        )

        // 1〜3 回目の起動が markHealthy() 前に連続クラッシュした状態を再現する。
        assertNotNull(guard.beginAttempt())
        now += 30_000L
        assertNotNull(guard.beginAttempt())
        now += 30_000L
        assertNotNull(guard.beginAttempt())
        now += 30_000L

        // 3 回連続未完了の次の起動でフック登録が自動抑止される。
        assertNull(guard.beginAttempt())
        assertTrue(guard.readState()?.blocked == true)
        assertTrue(warnings.any { it.contains("CRASH_GUARD_BLOCKED") })
        // 一時ファイルが残っていないことも確認する。
        assertFalse(File("${stateFile.path}.tmp").exists())
    }

    @Test
    fun expiresOldIncompleteBootOutsideWindow() {
        val stateFile = File(tempFolder.root, "crash_guard.properties")
        var now = 1_000L
        val guard = SystemServerCrashGuard(
            stateFile = stateFile,
            moduleVersion = 17,
            fingerprint = "fp-1",
            clock = { now },
            warnLogger = { _, _ -> },
        )

        assertNotNull(guard.beginAttempt())
        now += 30_000L
        assertNotNull(guard.beginAttempt()) // 未完了の起動が 1 回
        now += 30_000L
        assertNotNull(guard.beginAttempt()) // 未完了の起動が 2 回

        // 600 秒窓を超過すると未完了カウントがリセットされる。
        now += SystemServerCrashGuard.WINDOW_MS + 1L
        assertNotNull(guard.beginAttempt())
        val state = guard.readState()
        assertNotNull(state)
        assertFalse(state!!.blocked)
        assertEquals(0, state.consecutiveFailures)
    }

    @Test
    fun markHealthyClearsPendingAndFailureCount() {
        val stateFile = File(tempFolder.root, "crash_guard.properties")
        var now = 1_000L
        val guard = SystemServerCrashGuard(
            stateFile = stateFile,
            moduleVersion = 17,
            fingerprint = "fp-1",
            clock = { now },
            warnLogger = { _, _ -> },
        )

        assertNotNull(guard.beginAttempt())
        now += 10_000L
        val attempt = checkNotNull(guard.beginAttempt())
        now += SystemServerCrashGuard.HEALTHY_DELAY_MS
        assertTrue(attempt.markHealthy())

        val healthy = guard.readState()
        assertNotNull(healthy)
        assertFalse(healthy!!.pending)
        assertEquals(0, healthy.consecutiveFailures)
        assertFalse(healthy.blocked)

        now += 10_000L
        assertNotNull(guard.beginAttempt())
        assertEquals(0, guard.readState()?.consecutiveFailures)
    }

    @Test
    fun unblocksOnModuleVersionFingerprintOrResetEpochChangeAndTracksNextCrash() {
        val stateFile = File(tempFolder.root, "crash_guard.properties")
        var now = 1_000L

        fun triggerBlock(guard: SystemServerCrashGuard, epoch: Long = 0L) {
            assertNotNull(guard.beginAttempt(epoch))
            now += 10_000L
            assertNotNull(guard.beginAttempt(epoch))
            now += 10_000L
            assertNotNull(guard.beginAttempt(epoch))
            now += 10_000L
            assertNull(guard.beginAttempt(epoch))
        }

        val initialGuard = SystemServerCrashGuard(
            stateFile = stateFile,
            moduleVersion = 17,
            fingerprint = "fp-1",
            clock = { now },
            warnLogger = { _, _ -> },
        )
        triggerBlock(initialGuard)

        // モジュール版更新で解除され、直後の初回起動は pending=true で保持される。
        val updatedModuleGuard = SystemServerCrashGuard(
            stateFile = stateFile,
            moduleVersion = 18,
            fingerprint = "fp-1",
            clock = { now },
            warnLogger = { _, _ -> },
        )
        now += 10_000L
        assertNotNull(updatedModuleGuard.beginAttempt())
        assertTrue(updatedModuleGuard.readState()?.pending == true)
        assertEquals(18, updatedModuleGuard.readState()?.moduleVersion)

        // 新バージョンで再度ブロックさせた後、Build.FINGERPRINT 更新で解除される。
        now += 10_000L
        assertNotNull(updatedModuleGuard.beginAttempt())
        now += 10_000L
        assertNotNull(updatedModuleGuard.beginAttempt())
        now += 10_000L
        assertNull(updatedModuleGuard.beginAttempt())

        val otaGuard = SystemServerCrashGuard(
            stateFile = stateFile,
            moduleVersion = 18,
            fingerprint = "fp-2-ota",
            clock = { now },
            warnLogger = { _, _ -> },
        )
        now += 10_000L
        assertNotNull(otaGuard.beginAttempt())
        assertEquals("fp-2-ota", otaGuard.readState()?.fingerprint)

        // さらにブロックさせた後、RemotePreferences の resetEpoch 更新で解除される。
        now += 10_000L
        assertNotNull(otaGuard.beginAttempt())
        now += 10_000L
        assertNotNull(otaGuard.beginAttempt())
        now += 10_000L
        assertNull(otaGuard.beginAttempt())

        now += 10_000L
        assertNotNull(otaGuard.beginAttempt(remoteResetEpoch = 1L))
        val afterReset = otaGuard.readState()
        assertNotNull(afterReset)
        assertFalse(afterReset!!.blocked)
        assertTrue(afterReset.pending)
        assertEquals(1L, afterReset.resetEpoch)
    }

    @Test
    fun staleTimerAndStaleCancellationCannotWriteAcrossAttemptsOrVersions() {
        val file = tempFolder.newFile("guard.properties")
        val old = SystemServerCrashGuard(file, 17, "fp", clock = { 1_000L })
        val first = checkNotNull(old.beginAttempt())
        val scheduled = mutableListOf<Runnable>()
        var cancelled = 0
        repeat(2) {
            first.scheduleHealthyWith { task, delay ->
                assertEquals(SystemServerCrashGuard.HEALTHY_DELAY_MS, delay)
                scheduled.add(task)
                return@scheduleHealthyWith { cancelled++ }
            }
        }
        scheduled.first().run()
        assertTrue(old.readState()!!.pending)
        assertTrue(first.cancel())
        assertEquals(2, cancelled)

        val second = checkNotNull(old.beginAttempt())
        assertNotEquals(first.attemptId, second.attemptId)
        scheduled.last().run()
        first.markHealthy()
        first.cancel()
        assertEquals(second.attemptId, old.readState()!!.attemptId)
        assertEquals(0, old.readState()!!.consecutiveFailures)

        val updated = SystemServerCrashGuard(file, 18, "fp", clock = { 1_000L })
        checkNotNull(updated.beginAttempt(4L))
        val expected = updated.readState()
        second.markHealthy()
        second.cancel()
        assertEquals(expected, updated.readState())
        assertEquals(18, expected!!.moduleVersion)
        assertTrue(expected.pending)
    }

    @Test
    fun matchingIdWithWrongModuleVersionCannotBeCompleted() {
        val file = tempFolder.newFile("guard.properties")
        val guard = SystemServerCrashGuard(file, 17, "fp")
        val attempt = checkNotNull(guard.beginAttempt())
        file.writeText(file.readText().replace("moduleVersion=17", "moduleVersion=18"))
        attempt.markHealthy()
        attempt.cancel()
        assertEquals(18, guard.readState()!!.moduleVersion)
        assertEquals(attempt.attemptId, guard.readState()!!.attemptId)
    }

    @Test
    fun cancellationWaitsForRunningTimerBeforeReturning() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val file = object : File(tempFolder.root, "guard.properties") {
            @Volatile var pauseRead = false

            override fun isFile(): Boolean {
                if (pauseRead) {
                    pauseRead = false
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                return super.isFile()
            }
        }
        val guard = SystemServerCrashGuard(file, 17, "fp")
        val attempt = checkNotNull(guard.beginAttempt())
        lateinit var timer: Runnable
        attempt.scheduleHealthyWith { task, _ ->
            timer = task
            return@scheduleHealthyWith {}
        }
        val started = CountDownLatch(1)
        val cancelled = FutureTask {
            started.countDown()
            attempt.cancel()
        }
        // 永続化直前でタイマーを止め、取り消し側が先に完了できないことを確認する。
        file.pauseRead = true
        val running = FutureTask(timer, Unit)
        thread(isDaemon = true) { running.run() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            thread(isDaemon = true) { cancelled.run() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { cancelled.get(50, TimeUnit.MILLISECONDS) }
        } finally {
            release.countDown()
        }
        running.get(5, TimeUnit.SECONDS)
        assertTrue(cancelled.get(5, TimeUnit.SECONDS))
        assertFalse(guard.readState()!!.pending)
    }

    @Test
    fun rolledBackAttemptsPreserveRealFailuresAndDoNotExtendTheWindow() {
        val file = tempFolder.newFile("guard.properties")
        var now = 1_000L
        val guard = SystemServerCrashGuard(file, 17, "fp", clock = { now })
        checkNotNull(guard.beginAttempt())
        repeat(6) {
            now += 10_000
            val attempt = checkNotNull(guard.beginAttempt())
            assertThrows(IllegalStateException::class.java) {
                attempt.registerHooks<Unit> { error("登録失敗") }
            }
            val state = checkNotNull(guard.readState())
            assertFalse(state.pending)
            assertEquals(1, state.consecutiveFailures)
            assertEquals(1_000L, state.lastAttemptMs)
        }
        now = 1_001L + SystemServerCrashGuard.WINDOW_MS
        checkNotNull(guard.beginAttempt())
        assertEquals(0, guard.readState()!!.consecutiveFailures)
    }

    @Test
    fun failedLocalResetIsNotPublishedAndFailedRemoteResetIsRetried() {
        val local = InMemorySharedPreferences()
        val remote = InMemorySharedPreferences()
        local.commitSucceeds = false
        assertNull(SystemServerCrashGuard.incrementResetEpoch(local, remote))
        SystemServerCrashGuard.syncResetEpochToRemote(local, remote)
        assertEquals(0, remote.commitCount)

        local.commitSucceeds = true
        remote.commitSucceeds = false
        val reset = checkNotNull(SystemServerCrashGuard.incrementResetEpoch(local, remote))
        assertEquals(1L, reset.epoch)
        assertFalse(reset.synced)
        assertEquals(1, remote.commitCount)
        remote.commitSucceeds = true
        assertTrue(SystemServerCrashGuard.syncResetEpochToRemote(local, remote))
        assertEquals(2, remote.commitCount)
        assertTrue(SystemServerCrashGuard.syncResetEpochToRemote(local, remote))
        assertEquals(2, remote.commitCount)
    }

    @Test
    fun logsIoFailureWithoutSwallowingSilently() {
        // ディレクトリをファイルパスとして渡すことで書き込み I/O 例外を発生させる。
        val invalidFile = tempFolder.newFolder("not_a_file")
        val logged = mutableListOf<Pair<String, Throwable?>>()
        val guard = SystemServerCrashGuard(
            stateFile = invalidFile,
            moduleVersion = 17,
            fingerprint = "fp-1",
            warnLogger = { msg, err -> logged.add(msg to err) },
        )

        assertNotNull(guard.beginAttempt())
        assertTrue(logged.any { it.first.contains("CRASH_GUARD_WRITE_FAILED") || it.first.contains("CRASH_GUARD_RENAME_FAILED") })
    }
}
