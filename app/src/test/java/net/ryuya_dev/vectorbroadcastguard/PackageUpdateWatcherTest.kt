package net.ryuya_dev.vectorbroadcastguard

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PackageUpdateWatcherTest {
    @Test
    fun updateSkipsReplacingAdditionAndRepairsOnlyOnce() {
        val events = listOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED)
        val actions = events.mapNotNull { PackageUpdateWatcher.repairAction(it, replacing = true) }
        assertEquals(listOf(PackageUpdateWatcher.ACTION_REPAIR), actions)
        assertNull(PackageUpdateWatcher.repairAction(Intent.ACTION_PACKAGE_ADDED, replacing = true))
        assertEquals(
            PackageUpdateWatcher.ACTION_REPAIR,
            PackageUpdateWatcher.repairAction(Intent.ACTION_PACKAGE_ADDED, replacing = false),
        )
        assertEquals(
            PackageUpdateWatcher.ACTION_CLEANUP,
            PackageUpdateWatcher.repairAction(Intent.ACTION_PACKAGE_FULLY_REMOVED, replacing = false),
        )
    }
}
