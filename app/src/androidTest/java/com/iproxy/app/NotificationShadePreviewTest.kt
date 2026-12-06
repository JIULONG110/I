package com.iproxy.app

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iproxy.app.service.IVpnService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class NotificationShadePreviewTest {

    private fun runShellSync(cmd: String): String {
        val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val pfd = uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use {
            it.readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun findNodes(root: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        if (root == null) return emptyList()
        val out = mutableListOf<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo) {
            if (predicate(node)) out.add(node)
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { walk(it) }
            }
        }
        walk(root)
        return out
    }

    private fun dumpSubtree(node: AccessibilityNodeInfo?, depth: Int, sb: StringBuilder) {
        if (node == null || depth > 8) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        sb.append("  ".repeat(depth))
            .append(node.className?.toString()?.substringAfterLast('.') ?: "?")
            .append(" id=").append(node.viewIdResourceName ?: "-")
            .append(" text=").append(node.text ?: "-")
            .append(" desc=").append(node.contentDescription ?: "-")
            .append(" click=").append(node.isClickable)
            .append(" bounds=").append(rect.toShortString())
            .append('\n')
        for (i in 0 until node.childCount) {
            dumpSubtree(node.getChild(i), depth + 1, sb)
        }
    }

    private fun findOurNotificationRootAndToggle(): Pair<AccessibilityNodeInfo?, AccessibilityNodeInfo?> {
        val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
        for (win in uiAutomation.windows) {
            val root = win.root ?: continue
            val matches = findNodes(root) { n ->
                val txt = n.text?.toString()
                val vid = n.viewIdResourceName.orEmpty()
                vid.endsWith("tv_tube_node") ||
                    txt == "美国静态" ||
                    txt == "台湾Y01 | IEPL | x2 专线高速节点" ||
                    (txt == "I" && vid == "android:id/app_name_text")
            }
            for (m in matches) {
                // Walk up until we find a row container whose height >= 100px and contains an expand_button
                var cur: AccessibilityNodeInfo? = m
                var bestToggle: AccessibilityNodeInfo? = null
                var rowContainer: AccessibilityNodeInfo? = null
                repeat(8) {
                    val parent = cur?.parent ?: return@repeat
                    val toggles = findNodes(parent) { c ->
                        val vid = c.viewIdResourceName.orEmpty()
                        val desc = c.contentDescription?.toString().orEmpty()
                        vid.endsWith("expand_button") ||
                            (c.isClickable && (desc.contains("Expand", true) || desc.contains("Collapse", true) || desc.contains("展开") || desc.contains("收起")))
                    }
                    if (toggles.isNotEmpty()) {
                        bestToggle = toggles.first()
                        rowContainer = parent
                        return@repeat
                    }
                    cur = parent
                }
                if (bestToggle != null) return rowContainer to bestToggle
            }
        }
        return null to null
    }

    @Test
    fun notificationLayouts_matchNodeListStyle_andCaptureShadeStates() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val dm = context.resources.displayMetrics

        // 1. Verify inflated notification layouts match exact sizes and node-list typography
        val inflater = LayoutInflater.from(context)
        val rootParent = FrameLayout(context)
        val compactView = inflater.inflate(R.layout.notification_vpn_tube_compact, rootParent, false)
        val expandedView = inflater.inflate(R.layout.notification_vpn_tube, rootParent, false)

        val compactDp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 48f else 64f
        val expectedCompactH = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, compactDp, dm).roundToInt()
        val expectedExpandedH = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 115f, dm).roundToInt()
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, compactView.layoutParams.width)
        assertEquals(expectedCompactH, compactView.layoutParams.height)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, expandedView.layoutParams.width)
        assertEquals(expectedExpandedH, expandedView.layoutParams.height)

        val expectedNodePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, dm)
        val expectedSpeedPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9.5f, dm)
        val compactNodeTv = compactView.findViewById<TextView>(R.id.tv_tube_node)
        val compactSpeedTv = compactView.findViewById<TextView>(R.id.tv_tube_speed)
        val expandedNodeTv = expandedView.findViewById<TextView>(R.id.tv_tube_node)
        val expandedSpeedTv = expandedView.findViewById<TextView>(R.id.tv_tube_speed)
        assertNotNull(compactNodeTv)
        assertNotNull(compactSpeedTv)
        assertNotNull(expandedNodeTv)
        assertNotNull(expandedSpeedTv)
        assertEquals(expectedNodePx, compactNodeTv.textSize, 0.6f)
        assertEquals(expectedSpeedPx, compactSpeedTv.textSize, 0.6f)
        assertEquals(expectedNodePx, expandedNodeTv.textSize, 0.6f)
        assertEquals(expectedSpeedPx, expandedSpeedTv.textSize, 0.6f)

        // 2. Verify Notification has NO DecoratedCustomViewStyle template
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                instrumentation.uiAutomation.grantRuntimePermission(
                    context.packageName,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            }
        }
        IVpnService.ensureTubeNotificationChannel(context)
        val notification = IVpnService.buildTubeNotification(
            context = context,
            nodeText = "美国静态",
            speedText = "↑ 0 B/s   ↓ 0 B/s · VPN",
            frameIndex = 12
        )
        val template = notification.extras.getString(Notification.EXTRA_TEMPLATE)
        assertNotEquals("android.app.Notification\$DecoratedCustomViewStyle", template)

        // 3. Post notification and capture SystemUI collapsed & expanded screenshots
        val uiAutomation = instrumentation.uiAutomation
        val info = uiAutomation.serviceInfo
        if ((info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS) == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            uiAutomation.serviceInfo = info
        }

        val manager = context.getSystemService(NotificationManager::class.java)
        val log = StringBuilder()
        log.append("template=").append(template ?: "null").append('\n')
        log.append("compact_h_px=").append(compactView.layoutParams.height)
            .append(" expanded_h_px=").append(expandedView.layoutParams.height).append('\n')
        log.append("node_sp_px=").append(compactNodeTv.textSize)
            .append(" speed_sp_px=").append(compactSpeedTv.textSize).append('\n')

        runShellSync("mkdir -p /data/local/tmp/notif_shots")
        try {
            manager.notify(IVpnService.TUBE_NOTIFICATION_ID, notification)
            SystemClock.sleep(800L)
            runShellSync("cmd statusbar expand-notifications")
            SystemClock.sleep(1500L)

            val (row1, toggle1) = findOurNotificationRootAndToggle()
            val rowRect1 = Rect().also { row1?.getBoundsInScreen(it) }
            val togRect1 = Rect().also { toggle1?.getBoundsInScreen(it) }
            log.append("=== STATE 1 ===\n")
            log.append("row1=").append(rowRect1.toShortString())
                .append(" height=").append(rowRect1.height())
                .append(" toggleDesc=").append(toggle1?.contentDescription ?: "-")
                .append(" toggleBounds=").append(togRect1.toShortString()).append('\n')
            dumpSubtree(row1, 0, log)
            runShellSync("screencap -p /data/local/tmp/notif_shots/01_shade_state1.png")

            if (toggle1 != null && !togRect1.isEmpty) {
                runShellSync("input tap ${togRect1.centerX()} ${togRect1.centerY()}")
                SystemClock.sleep(1500L)
            } else {
                log.append("toggle1 not found via AccessibilityNodeInfo, trying gesture expand swipe\n")
                runShellSync("uiautomator dump /data/local/tmp/notif_shots/uidump_state1.xml")
                val w = dm.widthPixels
                runShellSync("input swipe ${w / 2} 260 ${w / 2} 620 250")
                SystemClock.sleep(1500L)
            }
            val (row2, toggle2) = findOurNotificationRootAndToggle()
            val rowRect2 = Rect().also { row2?.getBoundsInScreen(it) }
            val togRect2 = Rect().also { toggle2?.getBoundsInScreen(it) }
            log.append("=== STATE 2 ===\n")
            log.append("row2=").append(rowRect2.toShortString())
                .append(" height=").append(rowRect2.height())
                .append(" toggleDesc=").append(toggle2?.contentDescription ?: "-")
                .append(" toggleBounds=").append(togRect2.toShortString()).append('\n')
            dumpSubtree(row2, 0, log)
            runShellSync("screencap -p /data/local/tmp/notif_shots/02_shade_state2.png")

            // Make sure expanded state is captured with dynamic speed update as state 3 too
            val updated = IVpnService.buildTubeNotification(
                context = context,
                nodeText = "台湾Y01 | IEPL | x2 专线高速节点",
                speedText = "↑ 128 KB/s   ↓ 2.45 MB/s · VPN",
                frameIndex = 42
            )
            manager.notify(IVpnService.TUBE_NOTIFICATION_ID, updated)
            SystemClock.sleep(1000L)
            val (row3, toggle3) = findOurNotificationRootAndToggle()
            val rowRect3 = Rect().also { row3?.getBoundsInScreen(it) }
            val togRect3 = Rect().also { toggle3?.getBoundsInScreen(it) }
            if (rowRect3.height() < rowRect1.height() && !togRect3.isEmpty) {
                runShellSync("input tap ${togRect3.centerX()} ${togRect3.centerY()}")
                SystemClock.sleep(1500L)
            }
            runShellSync("screencap -p /data/local/tmp/notif_shots/03_shade_expanded_speed.png")

            // Persist diagnostics inside /data/local/tmp/notif_shots/shade_info.txt
            val encoded = android.util.Base64.encodeToString(log.toString().toByteArray(), android.util.Base64.NO_WRAP)
            runShellSync("sh -c 'echo $encoded | base64 -d > /data/local/tmp/notif_shots/shade_info.txt'")
        } finally {
            runShellSync("cmd statusbar collapse")
            manager.cancel(IVpnService.TUBE_NOTIFICATION_ID)
        }
    }
}
