package net.ryuya_dev.vectorbroadcastguard

import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam

/** 登録が確定した一世代のフックと監視処理をまとめて退避する。 */
internal class HotReloadController(
    val loader: ClassLoader,
    private val hotReloadGate: HotReloadGate,
    private val hasReceivers: () -> Boolean,
    packageWatcher: Runnable,
    clearPending: () -> Unit,
    cancelHealthy: () -> Unit,
) {
    var watcher: Runnable? = packageWatcher
        private set

    init {
        // 解除処理は逆順に実行されるため、タイマー停止を最後に登録する。
        hotReloadGate.addRetireAction {
            try {
                watcher?.run()
            } finally {
                watcher = null
            }
        }
        hotReloadGate.addRetireAction(clearPending)
        hotReloadGate.addRetireAction(cancelHealthy)
    }

    fun retire(save: (ClassLoader) -> Unit): Boolean {
        var saved = false
        if (!hotReloadGate.isRetired) {
            if (hasReceivers()) return false
            val retired = try {
                hotReloadGate.tryRetire {
                    // 最初の確認後に登録を終えたリレーも、書き込みロックの下で検出する。
                    if (hasReceivers()) throw ActiveReceiversPresentException()
                    save(loader)
                    saved = true
                }
            } catch (_: ActiveReceiversPresentException) {
                return false
            }
            if (!retired) return false
        }
        // 再入時や、ロック取得までに別の退避が完了した場合も、今回の引き継ぎ先に保存する。
        if (!saved) save(loader)
        return true
    }

    private class ActiveReceiversPresentException : RuntimeException()
}

/** 監視とフックの登録がすべて成功した場合だけ確定する。 */
internal fun <T> HookTransaction.commitOrRollback(register: () -> T): T {
    try {
        val result = register()
        commit()
        return result
    } catch (error: Throwable) {
        rollback()
        throw error
    }
}

/** 引き継げない場合や新世代の登録に失敗した場合も旧フックを残さない。 */
internal fun PendingOldHooks.reinstall(param: HotReloadedParam, install: (ClassLoader) -> Boolean): Boolean {
    track(param.oldHookHandles)
    return unhookAfter {
        if (!param.isSystemServer) return false
        val loader = param.savedInstanceState as? ClassLoader ?: return false
        install(loader)
    }
}
