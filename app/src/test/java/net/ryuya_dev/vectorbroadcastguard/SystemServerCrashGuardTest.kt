package net.ryuya_dev.vectorbroadcastguard

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        assertTrue(guard.beginAttempt())
        now += 30_000L
        assertTrue(guard.beginAttempt())
        now += 30_000L
        assertTrue(guard.beginAttempt())
        now += 30_000L

        // 3 回連続未完了の次の起動でフック登録が自動抑止される。
        assertFalse(guard.beginAttempt())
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

        assertTrue(guard.beginAttempt())
        now += 30_000L
        assertTrue(guard.beginAttempt()) // failures = 1
        now += 30_000L
        assertTrue(guard.beginAttempt()) // failures = 2

        // 600 秒窓を超過すると未完了カウントがリセットされる。
        now += SystemServerCrashGuard.WINDOW_MS + 1L
        assertTrue(guard.beginAttempt())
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

        assertTrue(guard.beginAttempt())
        now += 10_000L
        assertTrue(guard.beginAttempt()) // failures = 1
        now += SystemServerCrashGuard.HEALTHY_DELAY_MS
        guard.markHealthy()

        val healthy = guard.readState()
        assertNotNull(healthy)
        assertFalse(healthy!!.pending)
        assertEquals(0, healthy.consecutiveFailures)
        assertFalse(healthy.blocked)

        now += 10_000L
        assertTrue(guard.beginAttempt())
        assertEquals(0, guard.readState()?.consecutiveFailures)
    }

    @Test
    fun unblocksOnModuleVersionFingerprintOrResetEpochChangeAndTracksNextCrash() {
        val stateFile = File(tempFolder.root, "crash_guard.properties")
        var now = 1_000L

        fun triggerBlock(guard: SystemServerCrashGuard, epoch: Long = 0L) {
            assertTrue(guard.beginAttempt(epoch))
            now += 10_000L
            assertTrue(guard.beginAttempt(epoch))
            now += 10_000L
            assertTrue(guard.beginAttempt(epoch))
            now += 10_000L
            assertFalse(guard.beginAttempt(epoch))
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
        assertTrue(updatedModuleGuard.beginAttempt())
        assertTrue(updatedModuleGuard.readState()?.pending == true)
        assertEquals(18, updatedModuleGuard.readState()?.moduleVersion)

        // 新バージョンで再度ブロックさせた後、Build.FINGERPRINT 更新で解除される。
        now += 10_000L
        assertTrue(updatedModuleGuard.beginAttempt())
        now += 10_000L
        assertTrue(updatedModuleGuard.beginAttempt())
        now += 10_000L
        assertFalse(updatedModuleGuard.beginAttempt())

        val otaGuard = SystemServerCrashGuard(
            stateFile = stateFile,
            moduleVersion = 18,
            fingerprint = "fp-2-ota",
            clock = { now },
            warnLogger = { _, _ -> },
        )
        now += 10_000L
        assertTrue(otaGuard.beginAttempt())
        assertEquals("fp-2-ota", otaGuard.readState()?.fingerprint)

        // さらにブロックさせた後、RemotePreferences の resetEpoch 更新で解除される。
        now += 10_000L
        assertTrue(otaGuard.beginAttempt())
        now += 10_000L
        assertTrue(otaGuard.beginAttempt())
        now += 10_000L
        assertFalse(otaGuard.beginAttempt())

        now += 10_000L
        assertTrue(otaGuard.beginAttempt(remoteResetEpoch = 1L))
        val afterReset = otaGuard.readState()
        assertNotNull(afterReset)
        assertFalse(afterReset!!.blocked)
        assertTrue(afterReset.pending)
        assertEquals(1L, afterReset.resetEpoch)
    }

    @Test
    fun hotReloadCancelsOldTimerAndAvoidsFalseCrashCount() {
        val stateFile = File(tempFolder.root, "crash_guard.properties")
        var now = 1_000L
        val guard = SystemServerCrashGuard(
            stateFile = stateFile,
            moduleVersion = 17,
            fingerprint = "fp-1",
            clock = { now },
            warnLogger = { _, _ -> },
        )

        val cancelledCount = AtomicInteger(0)
        val scheduledTasks = mutableListOf<Runnable>()

        assertTrue(guard.beginAttempt())
        SystemServerCrashGuard.scheduleHealthyWith(
            delayMs = SystemServerCrashGuard.HEALTHY_DELAY_MS,
            action = { guard.markHealthy() },
            scheduler = { runnable, _ ->
                scheduledTasks.add(runnable)
                ; { cancelledCount.incrementAndGet() }
            },
        )

        // ホットリロード移行時に旧タイマーを解除し pending を安全にクリアする。
        SystemServerCrashGuard.cancelScheduledHealthy()
        guard.clearPendingForHotReload()
        assertEquals(1, cancelledCount.get())

        now += 5_000L
        assertTrue(guard.beginAttempt())
        assertEquals(0, guard.readState()?.consecutiveFailures)

        // 再予約後にさらに予約しても旧タイマーが解除される。
        SystemServerCrashGuard.scheduleHealthyWith(
            delayMs = SystemServerCrashGuard.HEALTHY_DELAY_MS,
            action = { guard.markHealthy() },
            scheduler = { runnable, _ ->
                scheduledTasks.add(runnable)
                ; { cancelledCount.incrementAndGet() }
            },
        )
        SystemServerCrashGuard.scheduleHealthyWith(
            delayMs = SystemServerCrashGuard.HEALTHY_DELAY_MS,
            action = { guard.markHealthy() },
            scheduler = { runnable, _ ->
                scheduledTasks.add(runnable)
                ; { cancelledCount.incrementAndGet() }
            },
        )
        assertEquals(2, cancelledCount.get())
        SystemServerCrashGuard.cancelScheduledHealthy()
        assertEquals(3, cancelledCount.get())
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

        assertTrue(guard.beginAttempt())
        assertTrue(logged.any { it.first.contains("CRASH_GUARD_WRITE_FAILED") || it.first.contains("CRASH_GUARD_RENAME_FAILED") })
    }
}
