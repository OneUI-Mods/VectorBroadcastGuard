package net.ryuya_dev.vectorbroadcastguard

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import net.ryuya_dev.vectorbroadcastguard.DexFeatureCacheAndProviderTest.InMemorySharedPreferences
import net.ryuya_dev.vectorbroadcastguard.InstallRepairReceiver.Companion.recordMirrors
import net.ryuya_dev.vectorbroadcastguard.InstallRepairReceiver.Companion.submitRepair
import net.ryuya_dev.vectorbroadcastguard.InstallRepairReceiver.Companion.trackedModules
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallRepairReceiverTest {
    @Test
    fun concurrentSubmissionsRunSeriallyAndCommitEveryMirrorUpdate() {
        val prefs = InMemorySharedPreferences()
        val packages = (1..32).map { "example.module$it" }
        recordMirrors(prefs, packages.joinToString("\n") { "Mirrored $it.old base.apk\nMirrored $it.gone base.apk" })

        val submitters = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        val done = CountDownLatch(packages.size)
        val workers = ConcurrentHashMap.newKeySet<Thread>()
        val running = AtomicInteger()
        val peak = AtomicInteger()
        try {
            val submissions = packages.map { name ->
                submitters.submit {
                    start.await()
                    submitRepair(finish = done::countDown) {
                        workers.add(Thread.currentThread())
                        peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                        try {
                            recordMirrors(prefs, "Cleaned $name.old\nMirrored $name base.apk\nRemoved $name.gone")
                        } finally {
                            running.decrementAndGet()
                        }
                    }
                }
            }
            start.countDown()
            submissions.forEach { it.get(5, TimeUnit.SECONDS) }
            assertTrue(done.await(5, TimeUnit.SECONDS))
        } finally {
            submitters.shutdownNow()
        }
        assertEquals(1, peak.get())
        assertEquals("VectorInstallRepair", workers.single().name)
        assertEquals(packages.toSet(), trackedModules(prefs).toSet())
        assertEquals(packages.toSet(), prefs.getStringSet("packages", null))
        assertEquals(packages.size + 1, prefs.commitCount)
        assertEquals(0, prefs.applyCount)
    }

    @Test
    fun rejectionFinishesTheBroadcastWithoutRunningTheJob() {
        var finished = 0
        var ran = false
        val reject = Executor { throw RejectedExecutionException() }
        submitRepair(reject, finish = { finished++ }) { ran = true }
        assertEquals(1, finished)
        assertFalse(ran)
    }

    @Test
    fun failedJobFinishesTheBroadcastOnce() {
        var finished = 0
        submitRepair(Executor { it.run() }, finish = { finished++ }) { error("修復失敗") }
        assertEquals(1, finished)
    }

    @Test
    fun timeoutKillsTheProcessAndClosesAllStreams() {
        val input = PipedInputStream()
        PipedOutputStream(input).use {
            // 書き込み側を開いたままにして、読み取りスレッドが終端を待つ状況を作る。
            val process = FakeProcess(input = input) { _, _ -> false }
            val result = runProcessWithInput(process, byteArrayOf(), timeoutMs = 10)
            assertTrue(result.timedOut)
            assertTrue(process.forced)
            assertEquals(listOf(10L, 500L), process.waits)
            process.assertClosed()
        }
    }

    @Test
    fun successAndNonzeroExitReturnOutputAndCloseAllStreams() {
        val script = "入力".toByteArray()
        for (code in listOf(0, 3)) {
            val process = FakeProcess(code = code)
            val result = runProcessWithInput(process, script)
            assertFalse(result.timedOut)
            assertEquals(code, result.exitCode)
            assertEquals("診断出力\n", result.output)
            assertNull(result.ioError)
            assertArrayEquals(script, process.stdin.toByteArray())
            assertFalse(process.forced)
            process.assertClosed()
        }
    }

    @Test
    fun brokenPipeStillCollectsOutputAndClosesAllStreams() {
        val process = FakeProcess(failWrite = true)
        val result = runProcessWithInput(process, byteArrayOf(1))
        assertTrue(result.ioError is IOException)
        assertEquals("診断出力\n", result.output)
        assertFalse(result.timedOut)
        process.assertClosed()
    }

    @Test
    fun interruptedWaitKillsTheLiveProcessAndClosesAllStreams() {
        val process = FakeProcess { _, _ -> throw InterruptedException() }
        assertThrows(InterruptedException::class.java) {
            runProcessWithInput(process, byteArrayOf())
        }
        assertTrue(process.forced)
        process.assertClosed()
    }

    @Test
    fun pipeLargerThanBufferDrainsEvenAfterTheCaptureLimit() {
        for (size in listOf(220 * 1024, 512 * 1024)) {
            val payload = "x".repeat(size)
            val input = PipedInputStream(64 * 1024)
            val output = PipedOutputStream(input)
            val writer = FutureTask { output.use { it.write(payload.toByteArray()) } }
            thread(isDaemon = true) { writer.run() }
            // 書き込みが完了するまでプロセスは終了しない。
            val process = FakeProcess(input = input) { timeout, unit ->
                try {
                    writer.get(timeout, unit)
                    true
                } catch (_: TimeoutException) {
                    false
                }
            }
            val result = runProcessWithInput(process, byteArrayOf(), timeoutMs = 5_000)
            assertFalse(result.timedOut)
            assertEquals(0, result.exitCode)
            assertNull(result.ioError)
            assertEquals(payload.take(256 * 1024), result.output)
            assertEquals(size > 256 * 1024, result.truncated)
            process.assertClosed()
        }
    }

    private class FakeProcess(
        private val code: Int = 0,
        failWrite: Boolean = false,
        input: InputStream = ByteArrayInputStream("診断出力\n".toByteArray()),
        private val awaitExit: (Long, TimeUnit) -> Boolean = { _, _ -> true },
    ) : Process() {
        val stdin = TrackedOutput(failWrite)
        private val stdout = TrackedInput(input)
        private val stderr = TrackedInput(ByteArrayInputStream(byteArrayOf()))
        val waits = mutableListOf<Long>()
        var forced = false
        private var alive = true

        override fun getOutputStream() = stdin
        override fun getInputStream() = stdout
        override fun getErrorStream() = stderr

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            waits.add(unit.toMillis(timeout))
            if (alive && awaitExit(timeout, unit)) alive = false
            return !alive
        }

        override fun waitFor(): Int = error("終了待ちには期限が必要です")
        override fun exitValue(): Int = code.also { check(!alive) }
        override fun isAlive() = alive
        override fun destroy() {
            alive = false
        }

        override fun destroyForcibly(): Process {
            forced = true
            destroy()
            return this
        }

        fun assertClosed() {
            assertFalse(alive)
            assertTrue(stdin.closed)
            assertTrue(stdout.closed)
            assertTrue(stderr.closed)
        }
    }

    private class TrackedInput(input: InputStream) : FilterInputStream(input) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }

    private class TrackedOutput(private val failWrite: Boolean) : ByteArrayOutputStream() {
        var closed = false

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (failWrite) throw IOException("Broken pipe")
            super.write(bytes, offset, length)
        }

        override fun close() {
            closed = true
            super.close()
        }
    }
}
