package net.ryuya_dev.vectorbroadcastguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** Gives Vector's isolated daemon a readable mirror of new IncFS module APKs. */
class InstallRepairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread({
            try {
                val packages = when (intent.action) {
                    Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED ->
                        listOfNotNull(intent.data?.schemeSpecificPart)
                    Intent.ACTION_PACKAGE_FULLY_REMOVED ->
                        listOfNotNull(intent.data?.schemeSpecificPart)
                    Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED ->
                        installedModules(context)
                    else -> emptyList()
                }.filter { PACKAGE_NAME.matches(it) }.distinct()
                if (packages.isNotEmpty()) {
                    repair(context, packages,
                        intent.action == Intent.ACTION_PACKAGE_FULLY_REMOVED)
                }
            } catch (error: Exception) {
                Log.w(TAG, "Could not repair Vector's incremental APK view", error)
            } finally {
                pending.finish()
            }
        }, "VectorInstallRepair").start()
    }

    private fun installedModules(context: Context): List<String> {
        val flags = PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong())
        return context.packageManager.getInstalledApplications(flags).asSequence()
            .filter { info ->
                info.metaData?.containsKey("xposedminversion") == true ||
                    runCatching {
                        ZipFile(File(info.sourceDir)).use { zip ->
                            zip.getEntry("META-INF/xposed/java_init.list") != null ||
                                zip.getEntry("assets/xposed_init") != null
                        }
                    }.getOrDefault(false)
            }
            .map { it.packageName }
            .toList()
    }

    private fun repair(context: Context, packages: List<String>, cleanup: Boolean) {
        // Package names are checked against PACKAGE_NAME before they enter this shell command.
        val mode = if (cleanup) "--cleanup " else ""
        val process = ProcessBuilder("su", "-c", "sh -s -- $mode${packages.joinToString(" ")}")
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
            Log.i(TAG, "Vector incremental repair: $result")
        } else {
            Log.w(TAG, "Vector incremental repair failed (${process.exitValue()}): $result")
        }
    }

    private companion object {
        const val TAG = "VectorBroadcastGuard"
        val PACKAGE_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    }
}
