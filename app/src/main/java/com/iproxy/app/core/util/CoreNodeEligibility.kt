package com.iproxy.app.core.util

import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.TransportNetwork

/** 校验节点是否兼容目标代理内核（支持单跳节点与链式代理递归校验）。 */
object CoreNodeEligibility {
    fun supports(
        node: ServerNode,
        core: ProxyCore,
        allNodes: List<ServerNode> = emptyList(),
        visitedIds: MutableSet<String> = mutableSetOf()
    ): Boolean {
        if (core != ProxyCore.SING_BOX) return true
        if (node.protocol == ProtocolType.PROXY_CHAIN) {
            if (!visitedIds.add(node.id)) return false
            if (allNodes.isEmpty()) return node.childNodeIds.isNotEmpty()
            val nodeMap = allNodes.associateBy { it.id }
            val hops = node.childNodeIds.mapNotNull { nodeMap[it] }
            return hops.isNotEmpty() && hops.all { hop ->
                supports(hop, core, allNodes, visitedIds.toMutableSet())
            }
        }
        if (node.pinSha256.isNotBlank()) return false
        if (node.protocol !in setOf(ProtocolType.VLESS, ProtocolType.VMESS, ProtocolType.TROJAN,
                ProtocolType.SHADOWSOCKS, ProtocolType.HYSTERIA2, ProtocolType.SOCKS, ProtocolType.HTTP)) return false
        return node.protocol !in setOf(ProtocolType.VLESS, ProtocolType.VMESS, ProtocolType.TROJAN) ||
            node.network in setOf(TransportNetwork.TCP, TransportNetwork.RAW, TransportNetwork.WS,
                TransportNetwork.GRPC, TransportNetwork.HTTPUPGRADE, TransportNetwork.QUIC)
    }
}
