package dev.ryuya.vectorbroadcastguard

import android.os.DeadObjectException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeadReceiverDeliveryTest {
    @Test
    fun recognizesTheSameProcessDeliveryAcrossSyntheticClassNames() {
        val delivery = frame("android.content.IIntentReceiver\$Stub\$Proxy", "performReceive")
        for (suffix in listOf("1", "7")) {
            val callback = frame("com.android.server.am.SameProcessApplicationThread\$\$ExternalSyntheticLambda" + suffix, "run")
            assertTrue(DeadReceiverDelivery.canSkip(failure(delivery, callback), "android.fg"))
        }
    }

    @Test
    fun preservesFailuresInOtherBindersAndThreads() {
        val delivery = frame("android.content.IIntentReceiver\$Stub\$Proxy", "performReceive")
        val callback = frame("com.android.server.am.SameProcessApplicationThread\$\$ExternalSyntheticLambda1", "run")
        val otherBinder = frame("android.app.IApplicationThread\$Stub\$Proxy", "schedulePing")
        assertFalse(DeadReceiverDelivery.canSkip(failure(delivery, callback), "Binder:123"))
        assertFalse(DeadReceiverDelivery.canSkip(failure(delivery), "android.fg"))
        assertFalse(DeadReceiverDelivery.canSkip(failure(otherBinder, callback), "android.fg"))
    }

    private fun frame(owner: String, method: String) = StackTraceElement(owner, method, null, -1)

    private fun failure(vararg frames: StackTraceElement) =
        DeadObjectException().apply { stackTrace = arrayOf(*frames) }
}
