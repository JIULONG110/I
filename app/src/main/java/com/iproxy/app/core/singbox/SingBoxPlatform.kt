package com.iproxy.app.core.singbox

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.NetworkInterface as BoxNetworkInterface
import java.net.NetworkInterface

/** 为 sing-box 提供 Android 网络接口、出站 socket 保护与原生 TUN 描述符直通。 */
internal class SingBoxPlatform(
    private val service: VpnService,
    private val physicalNetwork: () -> Network?,
    private val tunFdProvider: () -> ParcelFileDescriptor?
) : PlatformInterface {
    private val connectivity = service.getSystemService(ConnectivityManager::class.java)
    @Volatile private var listener: InterfaceUpdateListener? = null

    fun updateDefaultNetwork() {
        val network = physicalNetwork() ?: connectivity.allNetworks.firstOrNull { candidate ->
            connectivity.getNetworkCapabilities(candidate)?.let { caps ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            } == true
        }
        val name = network?.let { connectivity.getLinkProperties(it)?.interfaceName }
        val index = name?.let { runCatching { NetworkInterface.getByName(it)?.index }.getOrNull() } ?: -1
        val caps = network?.let { connectivity.getNetworkCapabilities(it) }
        listener?.updateDefaultInterface(
            name.orEmpty(), index,
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false,
            false
        )
    }

    override fun usePlatformAutoDetectInterfaceControl() = true

    override fun autoDetectInterfaceControl(fd: Int) {
        if (tunFdProvider() != null) {
            check(service.protect(fd)) { "sing-box 出站连接无法绕过 VPN" }
        } else {
            runCatching { service.protect(fd) }
        }
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        this.listener = listener
        updateDefaultNetwork()
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        if (this.listener === listener) this.listener = null
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val links = connectivity.allNetworks.mapNotNull { network ->
            val name = connectivity.getLinkProperties(network)?.interfaceName ?: return@mapNotNull null
            name to network
        }.toMap()
        val values = NetworkInterface.getNetworkInterfaces().toList().map { netInterface ->
            val network = links[netInterface.name]
            val properties = network?.let(connectivity::getLinkProperties)
            val caps = network?.let(connectivity::getNetworkCapabilities)
            BoxNetworkInterface().apply {
                setName(netInterface.name)
                setIndex(netInterface.index)
                setMTU(runCatching { netInterface.mtu }.getOrDefault(1500))
                setAddresses(Strings(netInterface.interfaceAddresses.mapNotNull { address ->
                    val ip = address.address?.hostAddress?.substringBefore('%') ?: return@mapNotNull null
                    "$ip/${address.networkPrefixLength}"
                }))
                setDNSServer(Strings(properties?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()))
                setGateway(Strings(properties?.routes?.mapNotNull { route ->
                    route.gateway?.takeUnless { it.isAnyLocalAddress }?.hostAddress
                } ?: emptyList()))
                var flags = 0
                if (runCatching { netInterface.isUp }.getOrDefault(false)) flags = flags or OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                if (runCatching { netInterface.isLoopback }.getOrDefault(false)) flags = flags or OsConstants.IFF_LOOPBACK
                if (runCatching { netInterface.isPointToPoint }.getOrDefault(false)) flags = flags or OsConstants.IFF_POINTOPOINT
                if (runCatching { netInterface.supportsMulticast() }.getOrDefault(false)) flags = flags or OsConstants.IFF_MULTICAST
                setFlags(flags)
                setType(when {
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> Libbox.InterfaceTypeWIFI
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> Libbox.InterfaceTypeCellular
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                })
                setMetered(caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false)
            }
        }
        val iterator = values.iterator()
        return object : NetworkInterfaceIterator {
            override fun hasNext() = iterator.hasNext()
            override fun next() = iterator.next()
        }
    }

    private class Strings(items: List<String>) : StringIterator {
        private val size = items.size
        private val iterator = items.iterator()
        override fun len() = size
        override fun hasNext() = iterator.hasNext()
        override fun next() = iterator.next()
    }

    override fun openTun(options: TunOptions): Int {
        val pfd = tunFdProvider() ?: error("Android TUN 接口尚未建立，无法启用 sing-box 原生 TUN")
        // 返回独立 dup 副本并将句柄所有权交给 libbox，防止内核停止或重建时关闭 IVpnService 持有的网络锁 TUN 句柄
        return ParcelFileDescriptor.dup(pfd.fileDescriptor).detachFd()
    }
    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun findConnectionOwner(ipProtocol: Int, sourceAddress: String, sourcePort: Int, destinationAddress: String, destinationPort: Int): ConnectionOwner = error("未启用进程识别")
    override fun underNetworkExtension() = false
    override fun includeAllNetworks() = false
    override fun readWIFIState(): WIFIState? = null
    override fun clearDNSCache() = Unit
    override fun sendNotification(notification: Notification) = Unit
    override fun cancelNotification(identifier: String, typeID: Int) = Unit
    override fun startNeighborMonitor(listener: NeighborUpdateListener) = Unit
    override fun closeNeighborMonitor(listener: NeighborUpdateListener) = Unit
    override fun registerMyInterface(name: String) = Unit
    override fun usePlatformShell() = false
    override fun checkPlatformShell(): Unit = error("未启用 Shell")
    override fun openShellSession(user: PlatformUser?, command: String?, environ: StringIterator?, term: String?, rows: Int, cols: Int): ShellSession = error("未启用 Shell")
    override fun lookupUser(username: String): PlatformUser = error("未启用用户查找")
    override fun lookupSFTPServer(): String = error("未启用 SFTP")
    override fun readSystemSSHHostKey(): String = error("未启用 SSH")
    override fun tailscaleHostname() = ""
    override fun usePlatformBridge() = false
    override fun createBridge(options: BridgeOptions): BridgeSession = error("未启用桥接")
}
