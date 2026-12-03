package net.ryuya_dev.vectorbroadcastguard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverLifetimeTest {
    @Test
    fun closingDuringRegistrationWaitsForTheRegisteredReceiver() {
        val lifetime = ReceiverLifetime()
        assertTrue(lifetime.beginRegistration())
        assertFalse(lifetime.close())
        assertFalse(lifetime.live)
        assertFalse(lifetime.beginRegistration())
        assertTrue(lifetime.finishRegistration(true))
        assertFalse(lifetime.close())
    }

    @Test
    fun closingAnAlreadyRegisteredReceiverOnlyQueuesOneCleanup() {
        val lifetime = ReceiverLifetime()
        assertTrue(lifetime.beginRegistration())
        assertFalse(lifetime.finishRegistration(true))
        assertTrue(lifetime.close())
        assertFalse(lifetime.close())
    }

    @Test
    fun rejectedFirstRegistrationReleasesTheBinder() {
        val lifetime = ReceiverLifetime()
        assertTrue(lifetime.beginRegistration())
        assertTrue(lifetime.finishRegistration(false))
        assertFalse(lifetime.live)
    }

    @Test
    fun rejectedSecondFilterKeepsTheFirstRegistration() {
        val lifetime = ReceiverLifetime()
        assertTrue(lifetime.beginRegistration())
        assertFalse(lifetime.finishRegistration(true))
        assertTrue(lifetime.beginRegistration())
        assertFalse(lifetime.finishRegistration(false))
        assertTrue(lifetime.live)
    }
}
