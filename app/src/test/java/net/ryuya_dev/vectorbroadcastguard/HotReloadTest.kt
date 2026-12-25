package net.ryuya_dev.vectorbroadcastguard

import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import java.lang.reflect.Proxy
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HotReloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val loader = checkNotNull(javaClass.classLoader)
    private val gate = HotReloadGate().apply { track() }
    private val events = mutableListOf<String>()
    private val watcher = Runnable { events.add("watcher") }

    private fun controller(hasReceivers: () -> Boolean = { false }) = HotReloadController(
        loader = loader,
        hotReloadGate = gate,
        hasReceivers = hasReceivers,
        packageWatcher = watcher,
        cancelAttempt = { events.add("cancel") },
        stopDex = { true },
    )

    private fun save(state: ClassLoader) {
        assertSame(loader, state)
        events.add("save")
    }

    @Test
    fun watcherRetiresAfterSavingAndStoppingCrashGuardOnlyOnce() {
        val controller = controller()
        assertSame(watcher, controller.watcher)
        assertTrue(controller.retire(::save))
        assertTrue(gate.isRetired)
        assertNull(controller.watcher)
        assertEquals(listOf("save", "cancel", "watcher"), events)

        assertTrue(controller.retire(::save))
        assertEquals(listOf("save", "cancel", "watcher", "save"), events)
    }

    @Test
    fun activeReceiversKeepTheWatcherAndSkipSaving() {
        val controller = controller { true }
        assertFalse(controller.retire(::save))
        assertFalse(gate.isRetired)
        assertSame(watcher, controller.watcher)
        assertTrue(events.isEmpty())
    }

    @Test
    fun receiverAppearingBetweenChecksAbortsRetirementAndAllowsRetry() {
        var checks = 0
        val controller = controller { ++checks == 2 }
        assertFalse(controller.retire(::save))
        assertEquals(2, checks)
        assertFalse(gate.isRetired)
        assertSame(watcher, controller.watcher)
        assertTrue(events.isEmpty())
        assertTrue(controller.retire(::save))
    }

    @Test
    fun failedSavePreservesTheGenerationForRetry() {
        val controller = controller()
        assertThrows(IllegalStateException::class.java) {
            controller.retire { error("保存失敗") }
        }
        assertFalse(gate.isRetired)
        assertSame(watcher, controller.watcher)
        assertTrue(events.isEmpty())
        assertTrue(controller.retire(::save))
    }

    @Test
    fun runningHookRejectsRetirementWithoutBlockingAndRetiredHookProceeds() {
        val controller = controller()
        val chain = proxy<Chain> { method ->
            check(method == "proceed")
            "original"
        }
        val result = gate.invoke(chain) {
            // フックを抜けるまで待つ実装なら、ここで期限切れになる。
            val attempt = FutureTask { controller.retire(::save) }
            thread(isDaemon = true) { attempt.run() }
            assertFalse(attempt.get(5, TimeUnit.SECONDS))
            "active"
        }
        assertEquals("active", result)
        assertTrue(events.isEmpty())
        assertSame(watcher, controller.watcher)
        assertTrue(controller.retire(::save))
        assertEquals("original", gate.invoke(chain) { error("退避済みです") })
    }

    @Test
    fun failedReinstallPropagatesCauseAndPreservesHostForNextUpdate() {
        val pending = PendingOldHooks()
        val failure = IllegalStateException("登録失敗")
        var calls = 0
        val state = HotReloadState(pending) { host ->
            assertSame(loader, host)
            events.add("install")
            if (calls++ == 0) throw failure
            controller()
        }
        assertFalse(state.retire(::save))
        val thrown = assertThrows(IllegalStateException::class.java) { state.reinstall(reloadParam()) }
        assertSame(failure, thrown)
        assertEquals(listOf("install", "first", "second"), events)
        assertEquals(0, pending.unhookAll())
        assertTrue(state.retire(::save))
        assertEquals("save", events.last())

        events.clear()
        state.reinstall(reloadParam())
        assertEquals(listOf("install", "first", "second"), events)
        assertTrue(state.retire(::save))
        assertTrue(gate.isFullyRetired)
        assertEquals(2, calls)
    }

    @Test
    fun invalidStateCannotReportSuccessOrLeaveOldHooks() {
        val pending = PendingOldHooks()
        val state = HotReloadState(pending) { error("登録対象外です") }
        for (param in listOf(reloadParam(systemServer = false), reloadParam(state = "invalid"), reloadParam(state = null))) {
            events.clear()
            assertThrows(IllegalStateException::class.java) { state.reinstall(param) }
            assertEquals(listOf("first", "second"), events)
            assertEquals(0, pending.pendingCount)
        }
        assertFalse(state.retire(::save))
    }

    @Test
    fun timeoutKeepsHooksActiveAndFailedRequiredCleanupMustBeRetried() {
        var idle = false
        var cancelled = 0
        var removals = 0
        val controller = HotReloadController(
            loader, gate, { false },
            packageWatcher = Runnable { if (++removals == 1) error("監視解除失敗") },
            cancelAttempt = { cancelled++; true },
            stopDex = { idle },
        )
        assertFalse(controller.retire(::save))
        assertFalse(gate.isRetired)
        assertTrue(events.isEmpty())
        assertEquals(0, cancelled)
        idle = true
        assertFalse(controller.retire(::save))
        assertTrue(gate.isRetired)
        assertFalse(gate.isFullyRetired)
        assertTrue(controller.retire(::save))
        assertTrue(gate.isFullyRetired)
        assertEquals(2, removals)
        assertEquals(1, cancelled)
        assertEquals(listOf("save", "save"), events)
    }

    @Test
    fun registrationAndTimerFailuresRollBackWithoutAccumulatingCrashes() {
        val guard = SystemServerCrashGuard(tempFolder.newFile("guard.properties"), 23, "fp")
        val failure = IllegalStateException("登録失敗")
        repeat(8) { index ->
            val attempt = checkNotNull(guard.beginAttempt())
            events.clear()
            val thrown = assertThrows(IllegalStateException::class.java) {
                attempt.registerHooks { transaction ->
                    transaction.addCleanup { watcher.run() }
                    if (index % 4 == 0) throw failure
                    transaction.addHook(hook("first"))
                    if (index % 4 == 1) throw failure
                    transaction.addHook(hook("second"))
                    if (index % 4 == 2) throw failure
                    attempt.scheduleHealthyWith { _, _ -> throw failure }
                }
            }
            assertSame(failure, thrown)
            val expected = when (index % 4) {
                0 -> listOf("watcher")
                1 -> listOf("first", "watcher")
                else -> listOf("second", "first", "watcher")
            }
            assertEquals(expected, events)
            val state = checkNotNull(guard.readState())
            assertFalse(state.pending)
            assertFalse(state.blocked)
            assertEquals(0, state.consecutiveFailures)
        }
    }

    @Test
    fun incompleteRollbackKeepsPendingAndRecordsCleanupFailure() {
        val guard = SystemServerCrashGuard(tempFolder.newFile("guard.properties"), 23, "fp")
        val attempt = checkNotNull(guard.beginAttempt())
        val thrown = assertThrows(IllegalStateException::class.java) {
            attempt.registerHooks<Unit> { transaction ->
                transaction.addCleanup { error("解除失敗") }
                error("登録失敗")
            }
        }
        assertEquals("登録失敗", thrown.message)
        assertEquals("解除失敗", thrown.suppressed.single().message)
        assertTrue(guard.readState()!!.pending)
    }

    private fun reloadParam(systemServer: Boolean = true, state: Any? = loader): HotReloadedParam =
        proxy { method ->
            when (method) {
                "getOldHookHandles" -> listOf(hook("first"), hook("second"))
                "isSystemServer" -> systemServer
                "getSavedInstanceState" -> state
                else -> error(method)
            }
        }

    private fun hook(name: String): HookHandle = proxy { method ->
        check(method == "unhook")
        events.add(name)
        null
    }

    private inline fun <reified T> proxy(crossinline call: (String) -> Any?): T =
        Proxy.newProxyInstance(loader, arrayOf(T::class.java)) { _, method, _ -> call(method.name) } as T
}
