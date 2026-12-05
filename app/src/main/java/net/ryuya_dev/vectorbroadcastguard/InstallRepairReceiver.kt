package net.ryuya_dev.vectorbroadcastguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import java.util.concurrent.TimeUnit

/** Gives Vector's isolated daemon a readable mirror of new IncFS module APKs. */
class InstallRepairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_REPAIR || intent.action == ACTION_CLEANUP) {
            if (sentFromUid != Process.INVALID_UID &&
                sentFromUid !in setOf(Process.SYSTEM_UID, Process.ROOT_UID)) {
                Log.w(TAG, "Rejected package repair request from uid=$sentFromUid")
                return
            }
        }
        val pending = goAsync()
        Thread({
            try {
                val packages = when (intent.action) {
                    Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED ->
                        listOfNotNull(intent.data?.schemeSpecificPart)
                    ACTION_REPAIR, ACTION_CLEANUP -> listOfNotNull(intent.data?.schemeSpecificPart)
                    Intent.ACTION_PACKAGE_FULLY_REMOVED ->
                        listOfNotNull(intent.data?.schemeSpecificPart)
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED ->
                        trackedModules(context) + context.packageName
                    else -> emptyList()
                }.filter { PACKAGE_NAME.matches(it) }.distinct()
                if (packages.isNotEmpty()) {
                    Log.i(TAG, "Package repair event ${intent.action}: count=${packages.size}")
                    repair(context, packages,
                        intent.action == Intent.ACTION_PACKAGE_FULLY_REMOVED || intent.action == ACTION_CLEANUP)
                }
            } catch (error: Exception) {
                Log.w(TAG, "Could not repair Vector's incremental APK view", error)
            } finally {
                pending.finish()
            }
        }, "VectorInstallRepair").start()
    }

    private fun trackedModules(context: Context): List<String> =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences("mirrored_modules", Context.MODE_PRIVATE)
            .getStringSet("packages", emptySet()).orEmpty().toList()

    private fun recordMirrors(context: Context, result: String) {
        val prefs = context.createDeviceProtectedStorageContext()
            .getSharedPreferences("mirrored_modules", Context.MODE_PRIVATE)
        val tracked = prefs.getStringSet("packages", emptySet()).orEmpty().toMutableSet()
        result.lineSequence().forEach { line ->
            val packageName = line.substringAfter(' ', "").substringBefore(' ')
            if (PACKAGE_NAME.matches(packageName)) {
                when {
                    line.startsWith("Cleaned ") || line.startsWith("Removed ") -> tracked.remove(packageName)
                    line.startsWith("Mirrored ") -> tracked.add(packageName)
                }
            }
        }
        prefs.edit().putStringSet("packages", tracked).apply()
    }

    private fun repair(context: Context, packages: List<String>, cleanup: Boolean) {
        // Package names are checked against PACKAGE_NAME before they enter this shell command.
        val mode = if (cleanup) "--cleanup " else ""
        val process = ProcessBuilder("/system/bin/su", "-c", "sh -s -- $mode${packages.joinToString(" ")}")
            .redirectErrorStream(true)
            .start()
        process.outputStream.use { output ->
            context.assets.open("repair-incfs.sh").use { input -> input.copyTo(output) }
        }
        if (!process.waitFor(8, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            Log.w(TAG, "Root repair timed out")
            return
        }
        val result = process.inputStream.bufferedReader().readText().trim()
        if (process.exitValue() == 0) {
            recordMirrors(context, result)
            Log.i(TAG, "Vector incremental repair: $result")
        } else {
            Log.w(TAG, "Vector incremental repair failed (${process.exitValue()}): $result")
        }
    }

    private companion object {
        const val TAG = "VectorBroadcastGuard"
        const val ACTION_REPAIR = "net.ryuya_dev.vectorbroadcastguard.REPAIR"
        const val ACTION_CLEANUP = "net.ryuya_dev.vectorbroadcastguard.CLEANUP"
        val PACKAGE_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    }
}
