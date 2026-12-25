package net.ryuya_dev.vectorbroadcastguard

import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam

/** 登録に失敗した世代でも、次の更新に必要なホストのクラスローダーを保持する。 */
internal class HotReloadState(
    private val pendingOldHooks: PendingOldHooks,
    private val install: (ClassLoader) -> HotReloadController,
) {
    private var loader: ClassLoader? = null
    private var generation: HotReloadController? = null

    @Synchronized
    fun start(host: ClassLoader) {
        if (generation != null) return
        loader = host
        generation = install(host)
    }

    @Synchronized
    fun retire(save: (ClassLoader) -> Unit): Boolean {
        generation?.let { return it.retire(save) }
        val host = loader ?: return false
        save(host)
        return true
    }

    @Synchronized
    fun reinstall(param: HotReloadedParam) {
        pendingOldHooks.track(param.oldHookHandles)
        pendingOldHooks.unhookAfter {
            check(param.isSystemServer) { "system_server 以外の再登録です" }
            val host = checkNotNull(param.savedInstanceState as? ClassLoader) { "引き継ぎ情報がありません" }
            check(generation?.isFullyRetired != false) { "旧世代の退避が完了していません" }
            generation = null
            // Vector が正常復帰を成功と判定するため、登録時の例外はそのまま呼び出し元へ返す。
            start(host)
        }
    }
}

/** 登録が確定した一世代のフックと監視処理をまとめて退避する。 */
internal class HotReloadController(
    private val loader: ClassLoader,
    private val hotReloadGate: HotReloadGate,
    private val hasReceivers: () -> Boolean,
    packageWatcher: Runnable,
    cancelAttempt: () -> Boolean,
    private val stopDex: () -> Boolean,
) {
    val isFullyRetired: Boolean get() = hotReloadGate.isFullyRetired
    var watcher: Runnable? = packageWatcher
        private set

    init {
        // 必須処理は逆順に実行され、失敗したものだけ次の退避要求で再試行される。
        hotReloadGate.addRequiredRetireAction {
            watcher?.run()
            watcher = null
            true
        }
        hotReloadGate.addRequiredRetireAction(cancelAttempt)
    }

    fun retire(save: (ClassLoader) -> Unit): Boolean {
        // ワーカーの終了待ちでフックを塞がない。時間切れならゲートと監視を稼働させたまま返す。
        if (!hotReloadGate.isRetired && (hasReceivers() || !stopDex())) return false
        var saved = false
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
        // 必須処理の再試行ではゲートが保存処理を呼ばないため、今回の引き継ぎ先にも保存する。
        if (!saved) save(loader)
        return true
    }

    private class ActiveReceiversPresentException : RuntimeException()
}

/** 監視・フック・タイマーを一括で登録し、完全に元に戻せた場合だけ未完了試行を取り消す。 */
internal fun <T> SystemServerCrashGuard.Attempt.registerHooks(register: (HookTransaction) -> T): T {
    val cleanupErrors = mutableListOf<Throwable>()
    val transaction = HookTransaction { cleanupErrors.add(it) }
    try {
        val result = register(transaction)
        transaction.commit()
        return result
    } catch (error: Throwable) {
        transaction.rollback()
        if (cleanupErrors.isEmpty()) {
            runCatching { check(cancel()) { "試行を取り消せません" } }
                .onFailure { cleanupErrors.add(it) }
        } else {
            runCatching { cancelTimer() }.onFailure { cleanupErrors.add(it) }
        }
        for (failure in cleanupErrors) if (failure !== error) error.addSuppressed(failure)
        throw error
    }
}
