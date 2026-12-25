package net.ryuya_dev.vectorbroadcastguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Handler
import android.util.Log

/** アプリを常駐させず、パッケージの変更を明示的なブロードキャストで転送する。 */
internal class PackageUpdateWatcher(
    private val context: Context,
    private val worker: Handler,
) : Runnable {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val name = intent.data?.schemeSpecificPart ?: return
            if (!PACKAGE_NAME.matches(name)) return
            val action = repairAction(intent.action, intent.getBooleanExtra(Intent.EXTRA_REPLACING, false))
                ?: return
            val repair = Intent(action)
                .setClassName(APP_PACKAGE, "$APP_PACKAGE.InstallRepairReceiver")
                .setData(Uri.fromParts("package", name, null))
            runCatching { context.sendBroadcast(repair) }
                .onFailure { Log.w(TAG, "Could not dispatch package repair for $name", it) }
        }
    }

    private var registered = false

    fun register() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        }
        context.registerReceiver(receiver, filter, null, worker, Context.RECEIVER_EXPORTED)
        registered = true
        Log.i(TAG, "Package update watcher registered")
    }

    override fun run() {
        if (!registered) return
        context.unregisterReceiver(receiver)
        registered = false
    }

    companion object {
        const val ACTION_REPAIR = "net.ryuya_dev.vectorbroadcastguard.REPAIR"
        const val ACTION_CLEANUP = "net.ryuya_dev.vectorbroadcastguard.CLEANUP"
        private const val APP_PACKAGE = "net.ryuya_dev.vectorbroadcastguard"
        private const val TAG = "VectorBroadcastGuard"
        private val PACKAGE_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")

        /** 更新時には追加通知も届くので、置換完了の通知だけを使う。 */
        fun repairAction(action: String?, replacing: Boolean): String? = when (action) {
            Intent.ACTION_PACKAGE_ADDED -> if (replacing) null else ACTION_REPAIR
            Intent.ACTION_PACKAGE_REPLACED -> ACTION_REPAIR
            Intent.ACTION_PACKAGE_FULLY_REMOVED -> ACTION_CLEANUP
            else -> null
        }
    }
}
