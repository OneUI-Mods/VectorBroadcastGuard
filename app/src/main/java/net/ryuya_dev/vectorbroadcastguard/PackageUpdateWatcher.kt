package net.ryuya_dev.vectorbroadcastguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Handler
import android.util.Log

/** Bridges system package events to our explicit receiver without a resident app process. */
internal class PackageUpdateWatcher(
    private val context: Context,
    private val worker: Handler,
) : Runnable {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val name = intent.data?.schemeSpecificPart ?: return
            if (!PACKAGE_NAME.matches(name)) return
            val action = when (intent.action) {
                Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED -> ACTION_REPAIR
                Intent.ACTION_PACKAGE_FULLY_REMOVED -> ACTION_CLEANUP
                else -> return
            }
            val repair = Intent(action)
                .setClassName(APP_PACKAGE, "$APP_PACKAGE.InstallRepairReceiver")
                .setData(Uri.fromParts("package", name, null))
            runCatching { context.sendBroadcast(repair) }
                .onFailure { Log.w(TAG, "Could not dispatch package repair for $name", it) }
        }
    }

    fun register() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        }
        context.registerReceiver(receiver, filter, null, worker, Context.RECEIVER_EXPORTED)
        Log.i(TAG, "Package update watcher registered")
    }

    override fun run() {
        runCatching { context.unregisterReceiver(receiver) }
            .onFailure { Log.w(TAG, "Could not unregister package watcher", it) }
    }

    companion object {
        const val ACTION_REPAIR = "net.ryuya_dev.vectorbroadcastguard.REPAIR"
        const val ACTION_CLEANUP = "net.ryuya_dev.vectorbroadcastguard.CLEANUP"
        private const val APP_PACKAGE = "net.ryuya_dev.vectorbroadcastguard"
        private const val TAG = "VectorBroadcastGuard"
        private val PACKAGE_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    }
}
