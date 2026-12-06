package net.ryuya_dev.vectorbroadcastguard

import android.content.IIntentReceiver
import android.os.Bundle

/** The reviewed modern queues keep the active delivery separately from ReceiverList.curBroadcast. */
internal class ReceiverRetirement(loader: ClassLoader, controller: Class<*>) {
    private val dex = BroadcastDexResolvers.resolveRetirement()
    private val queueClass = loader.loadClass(dex?.queueClass ?: "com.android.server.am.BroadcastQueueImpl")
    private val processQueue = loader.loadClass(dex?.processQueueClass ?: "com.android.server.am.BroadcastProcessQueue")
    private val record = loader.loadClass(dex?.recordClass ?: "com.android.server.am.BroadcastRecord")
    private val filter = loader.loadClass(dex?.filterClass ?: "com.android.server.am.BroadcastFilter")
    private val list = loader.loadClass(dex?.receiverListClass ?: "com.android.server.am.ReceiverList")
    private val process = loader.loadClass(dex?.processRecordClass ?: "com.android.server.am.ProcessRecord")
    private val service = controller.getField("mService")
    private val queue = controller.getField("mBroadcastQueue")
    private val registeredReceivers = controller.getField("mRegisteredReceivers")
    private val receiverApp = list.getField("app")
    private val filterList = filter.getField("receiverList")
    private val listReceiver = list.getField("receiver")
    private val getProcessQueue = queueClass.getMethod("getProcessQueue", process)
    private val activeBroadcast = processQueue.getField("mActive")
    private val activeIndex = processQueue.getField("mActiveIndex")
    private val targets = record.getField("receivers")
    private val delivery = record.getField("delivery")
    private val resultCode = record.getField("resultCode")
    private val resultData = record.getField("resultData")
    private val resultExtras = record.getField("resultExtras")
    private val resultAbort = record.getField("resultAbort")
    private val finish = queueClass.getMethod(
        "finishReceiverLocked", process, Int::class.javaPrimitiveType, String::class.java,
        Bundle::class.java, Boolean::class.javaPrimitiveType,
    )

    inner class Registration(private val controller: Any) {
        private val lock = checkNotNull(service.get(controller))
        private val broadcastQueue = queue.get(controller)
        private var ownerProcess: Any? = null

        fun unregister(receiver: VectorReceiverRelay, remove: () -> Unit) {
            synchronized(lock) {
                ownerProcess = registeredProcess(receiver)
                remove()
                ownerProcess?.let { finishLocked(receiver, it) }
            }
        }

        fun finishAbandoned(receiver: IIntentReceiver) {
            synchronized(lock) {
                val owner = ownerProcess ?: registeredProcess(receiver) ?: return
                finishLocked(receiver, owner)
            }
        }

        private fun registeredProcess(receiver: IIntentReceiver): Any? {
            val registered = registeredReceivers.get(controller) as Map<*, *>
            return registered[receiver.asBinder()]?.let { receiverApp.get(it) }
        }

        private fun finishLocked(receiver: IIntentReceiver, owner: Any) {
            val processState = getProcessQueue.invoke(broadcastQueue, owner) ?: return
            val active = activeBroadcast.get(processState) ?: return
            val index = activeIndex.getInt(processState)
            val target = (targets.get(active) as List<*>).getOrNull(index) ?: return
            if (!filter.isInstance(target)) return
            if (listReceiver.get(filterList.get(target)) !== receiver) return
            if ((delivery.get(active) as IntArray).getOrNull(index) != STATE_SCHEDULED) return
            // Advance only this dead receiver, preserving the previous ordered result.
            finish.invoke(
                broadcastQueue, owner, resultCode.getInt(active), resultData.get(active),
                resultExtras.get(active), resultAbort.getBoolean(active),
            )
        }
    }

    private companion object {
        const val STATE_SCHEDULED = 4
    }
}
