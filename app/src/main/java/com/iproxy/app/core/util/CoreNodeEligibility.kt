package com.iproxy.app.core.util

import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.TransportNetwork

/** Minimal shared capability filter before recommending or failing over to a node. */
object CoreNodeEligibility {
    fun supports(node: ServerNode, core: ProxyCore): Boolean {
        if (core != ProxyCore.SING_BOX) return true
        if (node.protocol !in setOf(ProtocolType.VLESS, ProtocolType.VMESS, ProtocolType.TROJAN,
                ProtocolType.SHADOWSOCKS, ProtocolType.HYSTERIA2, ProtocolType.SOCKS, ProtocolType.HTTP)) return false
        return node.protocol !in setOf(ProtocolType.VLESS, ProtocolType.VMESS, ProtocolType.TROJAN) ||
            node.network in setOf(TransportNetwork.TCP, TransportNetwork.RAW, TransportNetwork.WS,
                TransportNetwork.GRPC, TransportNetwork.HTTPUPGRADE, TransportNetwork.QUIC)
    }
}
