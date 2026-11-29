package com.iproxy.app.core.util

import com.iproxy.app.data.model.ServerNode

/**
 * 自动选最优节点的纯函数：挑最低延迟 + 切换判定（30% 阈值 + 5 分钟冷却）。
 * 延迟 <= 0 表示测速超时不可用；null 表示从未测速。
 */
object BestNodeSelector {

    /** 自动切换冷却：距上次自动切换不足 5 分钟不切，避免来回抖动。 */
    const val SWITCH_COOLDOWN_MS = 5 * 60 * 1000L

    /** 从已测速的单节点里挑延迟最低的；策略组/链式代理由 Xray 内部调度，不参与比较。 */
    fun pickBest(nodes: List<ServerNode>): ServerNode? =
        nodes.filter { !it.isGroupNode() }
            .filter { (it.latencyMs ?: -1L) > 0 }
            .minByOrNull { it.latencyMs ?: Long.MAX_VALUE }

    /**
     * 是否值得切换：新节点须比当前快 30% 以上，且距上次自动切换 ≥ 5 分钟。
     * 当前节点不可用（未测速/测速超时）而新节点可用时，同样视为值得切换。
     */
    fun shouldSwitch(currentMs: Long?, bestMs: Long?, lastSwitchMs: Long, nowMs: Long): Boolean {
        if (bestMs == null || bestMs <= 0) return false
        if (lastSwitchMs > 0 && nowMs - lastSwitchMs < SWITCH_COOLDOWN_MS) return false
        if (currentMs == null || currentMs <= 0) return true
        return bestMs < currentMs * 0.7
    }
}
