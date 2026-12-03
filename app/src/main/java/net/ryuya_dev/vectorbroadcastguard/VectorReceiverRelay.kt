package net.ryuya_dev.vectorbroadcastguard

import android.content.IIntentReceiver
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log

/** The registration in ActivityManager points here. Cross-process delivery stays on the worker. */
internal class VectorReceiverRelay(
    private val remote: IIntentReceiver,
    private val worker: Handler,
    private val unregister: (VectorReceiverRelay) -> Unit,
    private val finishAbandoned: (VectorReceiverRelay) -> Unit,
) : Binder(), IIntentReceiver, IBinder.DeathRecipient {
    private val binder = remote.asBinder()
    private val lock = Any()
    private val lifetime = ReceiverLifetime()
    private var listeningForDeath = false

    init {
        attachInterface(this, "android.content.IIntentReceiver")
    }

    override fun asBinder(): IBinder = this

    fun beginRegistration(): Boolean = synchronized(lock) {
        if (!lifetime.live) return@synchronized false
        if (!binder.isBinderAlive) {
            closeLocked()
            return@synchronized false
        }
        if (!listeningForDeath) {
            try {
                binder.linkToDeath(this, 0)
                listeningForDeath = true
            } catch (_: RemoteException) {
                // No local registration has been created for this receiver.
                closeLocked()
                return@synchronized false
            }
        }
        lifetime.beginRegistration()
    }

    fun finishRegistration(accepted: Boolean) = synchronized(lock) {
        if (lifetime.finishRegistration(accepted)) queueCleanup()
    }

    override fun binderDied() = close()

    fun close() = synchronized(lock) { closeLocked() }

    private fun closeLocked() {
        val detach = lifetime.close()
        worker.removeCallbacksAndMessages(this)
        if (detach) queueCleanup()
    }

    private fun finishAbandonedDelivery() {
        runCatching { finishAbandoned(this) }
            .onFailure { Log.w(TAG, "Could not advance a canceled Vector delivery", it) }
    }

    private fun queueCleanup() {
        worker.post {
            if (listeningForDeath) {
                runCatching { binder.unlinkToDeath(this, 0) }
            }
            runCatching { unregister(this) }
                .onFailure { Log.w(TAG, "Could not unregister a closed Vector receiver", it) }
        }
    }

    override fun performReceive(
        intent: Intent,
        resultCode: Int,
        data: String?,
        extras: Bundle?,
        ordered: Boolean,
        sticky: Boolean,
        sendingUser: Int,
    ) {
        synchronized(lock) {
            if (!lifetime.live) {
                // A broadcast can already hold the receiver by the time AMS unregisters it.
                worker.post(::finishAbandonedDelivery)
                return
            }
            worker.postAtTime({
                val canSend = synchronized(lock) {
                    lifetime.live && binder.isBinderAlive
                }
                if (!canSend) {
                    close()
                    finishAbandonedDelivery()
                    return@postAtTime
                }
                try {
                    remote.performReceive(intent, resultCode, data, extras, ordered, sticky, sendingUser)
                } catch (_: DeadObjectException) {
                    // A process may exit between our local liveness check and the Binder send.
                    close()
                } catch (error: Exception) {
                    Log.w(TAG, "Could not forward a Vector notification", error)
                    finishAbandonedDelivery()
                }
            }, this, SystemClock.uptimeMillis())
        }
    }

    private companion object {
        const val TAG = "VectorBroadcastGuard"
    }
}
