package net.ryuya_dev.vectorbroadcastguard

import dev.ryuya.xposedkit.HookTransaction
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
import org.junit.Test

class HotReloadTest {
    private val loader = checkNotNull(javaClass.classLoader)
    private val gate = HotReloadGate().apply { track() }
    private val events = mutableListOf<String>()
    private val watcher = Runnable { events.add("watcher") }

    private fun controller(hasReceivers: () -> Boolean = { false }) = HotReloadController(
        loader = loader,
        hotReloadGate = gate,
        hasReceivers = hasReceivers,
        packageWatcher = watcher,
        clearPending = { events.add("pending") },
        cancelHealthy = { events.add("timer") },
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
        assertEquals(listOf("save", "timer", "pending", "watcher"), events)

        assertTrue(controller.retire(::save))
        assertEquals(listOf("save", "timer", "pending", "watcher", "save"), events)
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
    fun allOldHooksAreReleasedOnceAfterInstallRegardlessOfResult() {
        val pending = PendingOldHooks()
        for (outcome in listOf(true, false, null)) {
            events.clear()
            val param = reloadParam()
            val install: (ClassLoader) -> Boolean = { state ->
                assertSame(loader, state)
                events.add("install")
                outcome ?: error("登録失敗")
            }
            if (outcome == null) {
                assertThrows(IllegalStateException::class.java) { pending.reinstall(param, install) }
            } else {
                assertEquals(outcome, pending.reinstall(param, install))
            }
            assertEquals(listOf("install", "first", "second"), events)
            assertEquals(0, pending.unhookAll())
        }
    }

    @Test
    fun skippedInstallAlsoReleasesOldHooks() {
        val pending = PendingOldHooks()
        val skipped = listOf(reloadParam(systemServer = false), reloadParam(state = "invalid"), reloadParam(state = null))
        for (param in skipped) {
            events.clear()
            assertFalse(pending.reinstall(param) { error("登録対象外です") })
            assertEquals(listOf("first", "second"), events)
            assertEquals(0, pending.pendingCount)
        }
    }

    @Test
    fun installationFailureRollsBackHooksAndWatcherInReverseOrder() {
        val transaction = HookTransaction()
        val failure = IllegalStateException("登録失敗")
        val thrown = assertThrows(IllegalStateException::class.java) {
            transaction.commitOrRollback<Unit> {
                transaction.addCleanup { watcher.run() }
                transaction.addHook(hook("first"))
                transaction.addHook(hook("second"))
                throw failure
            }
        }
        assertSame(failure, thrown)
        assertEquals(listOf("second", "first", "watcher"), events)
        transaction.rollback()
        assertEquals(listOf("second", "first", "watcher"), events)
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
