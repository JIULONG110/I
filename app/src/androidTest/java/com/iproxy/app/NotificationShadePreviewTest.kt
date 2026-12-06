package com.iproxy.app

import android.app.Notification
import android.os.Build
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iproxy.app.service.IVpnService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class NotificationShadePreviewTest {

    @Test
    fun notificationLayouts_matchNodeListStyle_andOmitDecoratedCustomViewStyle() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dm = context.resources.displayMetrics
        val inflater = LayoutInflater.from(context)
        val rootParent = FrameLayout(context)

        val compactView = inflater.inflate(R.layout.notification_vpn_tube_compact, rootParent, false)
        val expandedView = inflater.inflate(R.layout.notification_vpn_tube, rootParent, false)

        val compactDp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 48f else 64f
        val expectedCompactH = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, compactDp, dm).roundToInt()
        val expectedExpandedH = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 82f, dm).roundToInt()
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, compactView.layoutParams.width)
        assertEquals(expectedCompactH, compactView.layoutParams.height)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, expandedView.layoutParams.width)
        assertEquals(expectedExpandedH, expandedView.layoutParams.height)
        assertNull(compactView.background)
        assertNull(expandedView.background)

        val compactCapsule = compactView.findViewById<FrameLayout>(R.id.notif_tube_capsule)
        val expandedCapsule = expandedView.findViewById<FrameLayout>(R.id.notif_tube_capsule)
        assertNotNull(compactCapsule.background)
        assertNotNull(expandedCapsule.background)
        assertTrue(compactCapsule.clipToOutline)
        assertTrue(expandedCapsule.clipToOutline)
        val expectedCompactTubeH = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 44f else 54f
        assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, expectedCompactTubeH, dm).roundToInt(),
            compactCapsule.layoutParams.height)
        assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 68f, dm).roundToInt(),
            expandedCapsule.layoutParams.height)
        assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 30f, dm).roundToInt(),
            (expandedCapsule.layoutParams as FrameLayout.LayoutParams).marginStart)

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

        val notification = IVpnService.buildTubeNotification(
            context = context,
            nodeText = "美国静态",
            speedText = "↑ 0 B/s   ↓ 0 B/s · VPN",
            frameIndex = 12
        )
        val template = notification.extras.getString(Notification.EXTRA_TEMPLATE)
        assertNotEquals("android.app.Notification\$DecoratedCustomViewStyle", template)
    }
}
