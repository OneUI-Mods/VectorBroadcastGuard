package net.ryuya_dev.vectorbroadcastguard

/** AMS 呼び出しと Binder 死亡通知の双方から、受信側のロック下で参照する。 */
internal class ReceiverLifetime {
    var live = true
        private set
    private var registrations = 0
    private var registered = false
    private var cleanupQueued = false

    fun beginRegistration(): Boolean {
        if (!live) return false
        registrations++
        return true
    }

    fun finishRegistration(accepted: Boolean): Boolean {
        check(registrations > 0)
        registrations--
        registered = registered || accepted
        if (registrations == 0 && !registered) live = false
        return takeCleanup()
    }

    fun close(): Boolean {
        live = false
        return takeCleanup()
    }

    private fun takeCleanup(): Boolean {
        if (live || registrations != 0 || cleanupQueued) return false
        cleanupQueued = true
        return true
    }
}
