package net.ryuya_dev.vectorbroadcastguard

import org.luckypray.dexkit.DexKitBridge

/**
 * VectorBroadcastGuard の機能別 DexKit リゾルバー群。
 * services.jar 内の BroadcastController と BroadcastQueueImpl 系クラスを機能単位で解決する。
 */
internal object BroadcastDexResolvers {
    const val FEATURE_CONTROLLER = "broadcast_controller"
    const val FEATURE_RETIREMENT = "broadcast_retirement"
    val ALL_FEATURES = setOf(FEATURE_CONTROLLER, FEATURE_RETIREMENT)

    data class ControllerBindings(val controllerClass: String)

    data class RetirementBindings(
        val queueClass: String,
        val processQueueClass: String,
        val recordClass: String,
        val filterClass: String,
        val receiverListClass: String,
        val processRecordClass: String,
    )

    /** 機能: broadcast_controller */
    fun resolveController(cache: DexFeatureCache.Session): ControllerBindings? {
        val raw = cache.resolve(FEATURE_CONTROLLER) ?: return null
        return ControllerBindings(raw["controller"] ?: return null)
    }

    /** 機能: broadcast_retirement */
    fun resolveRetirement(cache: DexFeatureCache.Session): RetirementBindings? {
        val raw = cache.resolve(FEATURE_RETIREMENT) ?: return null
        return RetirementBindings(
            queueClass = raw["queue"] ?: return null,
            processQueueClass = raw["processQueue"] ?: return null,
            recordClass = raw["record"] ?: return null,
            filterClass = raw["filter"] ?: return null,
            receiverListClass = raw["receiverList"] ?: return null,
            processRecordClass = raw["processRecord"] ?: return null,
        )
    }

    /** アプリプロセス側の DexKitProvider から呼び出される機能別スキャン実装。 */
    internal fun scanFeature(feature: String, bridge: DexKitBridge): Map<String, String>? =
        when (feature) {
            FEATURE_CONTROLLER -> scanController(bridge)
            FEATURE_RETIREMENT -> scanRetirement(bridge)
            else -> null
        }

    private fun scanController(bridge: DexKitBridge): Map<String, String>? {
        val controller = bridge.findClass {
            searchPackages("com.android.server.am")
            matcher {
                fields {
                    add { name = "mRegisteredReceivers" }
                    add { name = "mBroadcastQueue" }
                }
                methods {
                    add {
                        name = "registerReceiverWithFeatureTraced"
                        returnType = "android.content.Intent"
                        paramCount = 9
                    }
                    add {
                        name = "unregisterReceiverTraced"
                        paramTypes("android.content.IIntentReceiver")
                    }
                }
            }
        }.singleOrNull()?.name ?: return null
        return mapOf("controller" to controller)
    }

    private fun scanRetirement(bridge: DexKitBridge): Map<String, String>? {
        val processQueue = bridge.findClass {
            searchPackages("com.android.server.am")
            matcher {
                fields {
                    add { name = "mActive" }
                    add { name = "mActiveIndex"; type = "int" }
                }
            }
        }.singleOrNull()?.name ?: return null

        val record = bridge.findClass {
            searchPackages("com.android.server.am")
            matcher {
                fields {
                    add { name = "receivers"; type = "java.util.List" }
                    add { name = "delivery"; type = "int[]" }
                    add { name = "resultCode"; type = "int" }
                    add { name = "resultAbort"; type = "boolean" }
                }
            }
        }.singleOrNull()?.name ?: return null

        val receiverList = bridge.findClass {
            searchPackages("com.android.server.am")
            matcher {
                fields {
                    add { name = "receiver"; type = "android.content.IIntentReceiver" }
                    add { name = "app" }
                }
            }
        }.singleOrNull()?.name ?: return null

        val filter = bridge.findClass {
            searchPackages("com.android.server.am")
            matcher {
                superClass = "android.content.IntentFilter"
                fields {
                    add { name = "receiverList"; type = receiverList }
                }
            }
        }.singleOrNull()?.name ?: return null

        val finishMethod = bridge.findMethod {
            searchPackages("com.android.server.am")
            matcher {
                declaredClass {
                    superClass = "com.android.server.am.BroadcastQueue"
                }
                name = "finishReceiverLocked"
                paramCount = 5
            }
        }.singleOrNull() ?: return null

        val processRecord = finishMethod.paramTypeNames.getOrNull(0) ?: return null
        return mapOf(
            "queue" to finishMethod.declaredClassName,
            "processQueue" to processQueue,
            "record" to record,
            "filter" to filter,
            "receiverList" to receiverList,
            "processRecord" to processRecord,
        )
    }
}
