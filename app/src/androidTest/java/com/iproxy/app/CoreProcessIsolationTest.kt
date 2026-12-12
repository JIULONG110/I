package com.iproxy.app

import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.service.IVpnService
import com.iproxy.app.service.VpnCoreSwitcher
import com.iproxy.app.service.VpnProcessEventReceiver
import com.iproxy.app.service.VpnProcessBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket

/** Native cores run outside the UI process; state events return to the UI process. */
@RunWith(AndroidJUnit4::class)
class CoreProcessIsolationTest {
    @Test
    fun realTunSurvivesBothCoreTransitions() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(VpnService.prepare(context) == null) {
            "CI must grant ACTIVATE_VPN before the real TUN regression test"
        }
        val storage = AppStorage(context)
        val savedSettings = storage.getSettingsOnce()
        val savedNodes = storage.readNodesSync()
        val savedNodeId = storage.getSelectedNodeIdSync()
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        fun vpnNetworkPresent(): Boolean = connectivity.allNetworks.any { network ->
            connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        val node = ServerNode(name = "真实 TUN 测试", protocol = ProtocolType.SOCKS,
            server = "127.0.0.1", port = 9)
        fun freePort() = ServerSocket(0).use { it.localPort }
        val socksPort = freePort()
        var httpPort = freePort()
        while (httpPort == socksPort || httpPort == socksPort + 2) httpPort = freePort()
        try {
            storage.saveNodesSync(listOf(node))
            storage.setSelectedNodeIdSync(node.id)
            storage.updateSettings { it.copy(proxyCore = ProxyCore.XRAY,
                routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false,
                proxyOnlyMode = false, autoReconnect = false,
                socksPort = socksPort, httpPort = httpPort) }
            IVpnService.start(context)
            withTimeout(35_000) {
                while (IVpnService.runtimeState.value.status != VpnStatus.CONNECTED) {
                    check(IVpnService.runtimeState.value.status != VpnStatus.ERROR) {
                        IVpnService.runtimeState.value.lastError.orEmpty()
                    }
                    delay(50)
                }
            }
            assertEquals("Xray", IVpnService.runtimeState.value.coreVersion)

            storage.updateSettings { it.copy(proxyCore = ProxyCore.SING_BOX) }
            assertTrue(VpnCoreSwitcher.request(context, ProxyCore.XRAY, reconnect = true))
            withTimeout(45_000) {
                while (IVpnService.runtimeState.value.status != VpnStatus.CONNECTED ||
                    IVpnService.runtimeState.value.coreVersion != "sing-box") delay(50)
            }
            withTimeout(5_000) { while (VpnCoreSwitcher.isSwitching()) delay(50) }
            withTimeout(5_000) { while (!vpnNetworkPresent()) delay(50) }

            // A home-page stop must release the OS-owned VPN, including sing-box's dup TUN fd.
            IVpnService.stop(context)
            withTimeout(10_000) {
                while (VpnProcessBridge.vpnProcessPid(context) != null ||
                    IVpnService.runtimeState.value.status != VpnStatus.DISCONNECTED ||
                    vpnNetworkPresent()) delay(50)
            }

            IVpnService.start(context)
            withTimeout(35_000) {
                while (IVpnService.runtimeState.value.status != VpnStatus.CONNECTED) {
                    check(IVpnService.runtimeState.value.status != VpnStatus.ERROR) {
                        IVpnService.runtimeState.value.lastError.orEmpty()
                    }
                    delay(50)
                }
            }

            storage.updateSettings { it.copy(proxyCore = ProxyCore.XRAY) }
            assertTrue(VpnCoreSwitcher.request(context, ProxyCore.SING_BOX, reconnect = true))
            withTimeout(45_000) {
                while (IVpnService.runtimeState.value.status != VpnStatus.CONNECTED ||
                    IVpnService.runtimeState.value.coreVersion != "Xray") delay(50)
            }
            withTimeout(5_000) { while (!vpnNetworkPresent()) delay(50) }
            IVpnService.stop(context)
            withTimeout(10_000) {
                while (VpnProcessBridge.vpnProcessPid(context) != null ||
                    IVpnService.runtimeState.value.status != VpnStatus.DISCONNECTED ||
                    vpnNetworkPresent()) delay(50)
            }
        } finally {
            withTimeout(5_000) { while (VpnCoreSwitcher.isSwitching()) delay(50) }
            IVpnService.stop(context)
            storage.updateSettings { savedSettings }
            storage.saveNodesSync(savedNodes)
            storage.setSelectedNodeIdSync(savedNodeId)
            VpnCoreSwitcher.request(context, savedSettings.proxyCore, reconnect = false)
            withTimeout(10_000) { while (VpnCoreSwitcher.isSwitching()) delay(50) }
        }
    }

    @Test
    fun vpnCoreAndStateReceiverRunInSeparateProcesses() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = context.packageManager.getServiceInfo(ComponentName(context, IVpnService::class.java), 0)
        val receiver = context.packageManager.getReceiverInfo(ComponentName(context, VpnProcessEventReceiver::class.java), 0)
        assertEquals("${context.packageName}:vpn", service.processName)
        assertEquals(context.packageName, receiver.processName)
    }

    @Test
    fun switchingBothCoresKeepsUiProcessAndReconnects() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uiPid = Process.myPid()
        val storage = AppStorage(context)
        val savedSettings = storage.getSettingsOnce()
        val savedNodes = storage.readNodesSync()
        val savedNodeId = storage.getSelectedNodeIdSync()
        val node = ServerNode(name = "进程切换测试", protocol = ProtocolType.SOCKS,
            server = "127.0.0.1", port = 9)
        fun freePort() = ServerSocket(0).use { it.localPort }
        val socksPort = freePort()
        var httpPort = freePort()
        while (httpPort == socksPort || httpPort == socksPort + 2) httpPort = freePort()
        try {
            storage.saveNodesSync(listOf(node))
            storage.setSelectedNodeIdSync(node.id)
            storage.updateSettings { it.copy(proxyCore = ProxyCore.XRAY,
                routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false,
                proxyOnlyMode = true, autoReconnect = false,
                socksPort = socksPort, httpPort = httpPort) }

            IVpnService.start(context)
            withTimeout(25_000) {
                while (IVpnService.runtimeState.value.status != VpnStatus.CONNECTED) {
                    check(IVpnService.runtimeState.value.status != VpnStatus.ERROR) {
                        IVpnService.runtimeState.value.lastError.orEmpty()
                    }
                    delay(50)
                }
            }
            val firstVpnPid = requireNotNull(com.iproxy.app.service.VpnProcessBridge.vpnProcessPid(context))
            assertNotEquals(uiPid, firstVpnPid)

            storage.updateSettings { it.copy(proxyCore = ProxyCore.SING_BOX) }
            assertTrue(VpnCoreSwitcher.request(context, ProxyCore.XRAY, reconnect = true))
            withTimeout(40_000) {
                while (IVpnService.runtimeState.value.status != VpnStatus.CONNECTED ||
                    IVpnService.runtimeState.value.coreVersion != "sing-box") delay(50)
            }
            val secondVpnPid = requireNotNull(com.iproxy.app.service.VpnProcessBridge.vpnProcessPid(context))
            assertNotEquals(firstVpnPid, secondVpnPid)
            assertEquals(uiPid, Process.myPid())

            withTimeout(5_000) {
                while (VpnCoreSwitcher.isSwitching()) delay(50)
            }

            storage.updateSettings { it.copy(proxyCore = ProxyCore.XRAY) }
            assertTrue(VpnCoreSwitcher.request(context, ProxyCore.SING_BOX, reconnect = true))
            withTimeout(40_000) {
                while (IVpnService.runtimeState.value.status != VpnStatus.CONNECTED ||
                    IVpnService.runtimeState.value.coreVersion != "Xray") delay(50)
            }
            assertNotEquals(secondVpnPid, com.iproxy.app.service.VpnProcessBridge.vpnProcessPid(context))
            assertEquals(uiPid, Process.myPid())

            withTimeout(5_000) { while (VpnCoreSwitcher.isSwitching()) delay(50) }
            // sing-box now supports FakeIP; switching with this setting should stay on sing-box.
            storage.updateSettings { it.copy(proxyCore = ProxyCore.SING_BOX, enableFakeDns = true) }
            assertTrue(VpnCoreSwitcher.request(context, ProxyCore.XRAY, reconnect = true))
            withTimeout(85_000) { while (VpnCoreSwitcher.isSwitching()) delay(50) }
            assertEquals(ProxyCore.SING_BOX, storage.getSettingsOnce().proxyCore)
            assertEquals(VpnStatus.CONNECTED, IVpnService.runtimeState.value.status)
            assertEquals("sing-box", IVpnService.runtimeState.value.coreVersion)
        } finally {
            withTimeout(5_000) {
                while (VpnCoreSwitcher.isSwitching()) delay(50)
            }
            IVpnService.stop(context)
            storage.updateSettings { savedSettings }
            storage.saveNodesSync(savedNodes)
            storage.setSelectedNodeIdSync(savedNodeId)
            VpnCoreSwitcher.request(context, savedSettings.proxyCore, reconnect = false)
            withTimeout(10_000) {
                while (VpnCoreSwitcher.isSwitching()) delay(50)
            }
        }
    }
}
