package net.ryuya_dev.vectorbroadcastguard

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import net.ryuya_dev.vectorbroadcastguard.DexFeatureCacheAndProviderTest.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameworkServiceConnectionTest {
    @Test
    fun deathDuringPreferenceLookupPreventsPublicationAndWarmup() {
        val worker = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val service = Any()
        var lookups = 0
        var warmups = 0
        val connections = ServiceConnections<Any>(worker, { _, _ ->
            lookups++
            started.countDown()
            resume.await(5, TimeUnit.SECONDS)
            InMemorySharedPreferences()
        }) { warmups++ }
        try {
            connections.bind(service)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            connections.died(service)
            resume.countDown()
            worker.submit {}.get(5, TimeUnit.SECONDS)
            assertNull(connections.current)
            assertEquals(1, lookups)
            assertEquals(0, warmups)
        } finally {
            resume.countDown()
            worker.shutdownNow()
        }
    }

    @Test
    fun reconnectingSameInstanceInvalidatesEarlierQueuedBind() {
        val queue = ArrayDeque<Runnable>()
        val service = Any()
        var warmups = 0
        val connections = ServiceConnections<Any>(
            Executor { queue.addLast(it) },
            { _, _ -> InMemorySharedPreferences() },
        ) { warmups++ }
        connections.bind(service)
        connections.died(service)
        connections.bind(service)
        queue.removeFirst().run()
        assertNull(connections.current)
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertEquals(1, warmups)
        assertSame(service, connections.current?.service)
    }

    @Test
    fun obsoleteBindAndLateDeathCannotReplaceOrClearNewConnection() {
        val queue = ArrayDeque<Runnable>()
        val worker = Executor { queue.addLast(it) }
        fun drain() {
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }
        // 値が等しくても別インスタンスのサービスから届いた切断は無視する。
        data class Service(val name: String)
        val first = Service("service")
        val next = Service("service")
        val dex = InMemorySharedPreferences()
        val guard = InMemorySharedPreferences()
        val connected = mutableListOf<Service>()
        val connections = ServiceConnections<Service>(worker, { _, group ->
            if (group == DexFeatureCache.REMOTE_GROUP) dex else guard
        }) { connected.add(it) }
        connections.bind(first)
        connections.died(first)
        connections.bind(first)
        connections.bind(next)
        drain()
        assertSame(next, connected.single())
        val active = checkNotNull(connections.current)
        assertSame(next, active.service)
        assertSame(dex, active.dex)
        assertSame(guard, active.guard)
        connections.died(first)
        drain()
        assertSame(active, connections.current)
        connections.died(next)
        assertNull(connections.current)
        drain()
        assertNull(connections.current)
    }
}
