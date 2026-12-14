package vn.lynk.music

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.kotlinytmusicscraper.Track
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class TransportBoundsTest {
    @Test fun widePlayerHasLargeTransportControls() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bounds") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val queue = listOf(Track("a1234567890", "Một"), Track("b1234567890", "Hai"))
        app.getSharedPreferences("playback", Context.MODE_PRIVATE).edit()
            .putString("session", Resume(queue, 0, 0).encode()).commit()
        val ui = instrumentation.uiAutomation
        val activity = instrumentation.startActivitySync(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            val labels = setOf("Phát ngẫu nhiên", "Bài trước", "Phát", "Bài tiếp", "Lặp lại")
            val bounds = mutableMapOf<String, Rect>()
            fun visit(node: AccessibilityNodeInfo, parentBounds: Rect? = null) {
                val target = if (node.isClickable) Rect().also(node::getBoundsInScreen) else parentBounds
                val label = node.contentDescription?.toString()
                if (label != null && label in labels && target != null) bounds[label] = target
                for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, target) }
            }
            val deadline = SystemClock.elapsedRealtime() + 10000
            while (SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(200)
                bounds.clear()
                ui.rootInActiveWindow?.let { visit(it) }
                if (bounds.keys == labels) break
            }
            val min = 64 * activity.resources.displayMetrics.density
            println("Transport bounds (minimum ${min}px): $bounds")
            assertTrue("Missing controls: ${labels - bounds.keys}", bounds.keys == labels)
            bounds.forEach { (label, rect) ->
                assertTrue("$label: $rect", rect.width() >= min && rect.height() >= min)
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
