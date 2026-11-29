package dev.ryuya.vectorbroadcastguard

import android.os.DeadObjectException

internal object DeadReceiverDelivery {
    private const val FOREGROUND_THREAD = "android.fg"
    private const val RECEIVER_PROXY = "android.content.IIntentReceiver\$Stub\$Proxy"
    private const val SAME_PROCESS_CALLBACK = "com.android.server.am.SameProcessApplicationThread\$"

    fun canSkip(failure: DeadObjectException, threadName: String): Boolean {
        if (threadName != FOREGROUND_THREAD) return false
        val frames = failure.stackTrace
        return frames.any { it.className == RECEIVER_PROXY && it.methodName == "performReceive" } &&
            frames.any {
                it.className.startsWith(SAME_PROCESS_CALLBACK) && it.methodName == "run"
            }
    }
}
