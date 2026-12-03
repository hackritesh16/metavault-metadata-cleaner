package com.metavault.cleaner

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoProcessingUiTest {
    @Test fun longOperationShowsMetricsAndAcceptsCancel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val cancelled = CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val start = SystemClock.elapsedRealtime() - 4_000
                activity.setContent {
                    AuroraTheme(photoBackground = false) {
                        VideoProcessing("sample.mp4", start,
                            VideoProgress("Removing container metadata", 60, 24_000_000, 6_000_000),
                            stopping = false, onCancel = { cancelled.countDown() })
                    }
                }
            }
            fun nodes(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
                yield(root)
                for (i in 0 until root.childCount) root.getChild(i)?.let { yieldAll(nodes(it)) }
            }
            val expected = setOf("60%", "sample.mp4", "Removing container metadata", "Original size", "Output size",
                "Elapsed time", "Est. remaining", "Running locally", "Cancel Operation")
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (SystemClock.elapsedRealtime() < deadline) {
                val visible = automation.rootInActiveWindow?.let { nodes(it).toList() }.orEmpty()
                if (visible.map { it.text?.toString() }.containsAll(expected)) {
                    val screenshot = automation.takeScreenshot()
                    File(instrumentation.targetContext.filesDir, "video-progress-test.png").outputStream().use {
                        screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                    screenshot.recycle()
                    val label = visible.first { it.text?.toString() == "Cancel Operation" }
                    val button = generateSequence(label) { it.parent }.first { it.isClickable }
                    assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    assertTrue(cancelled.await(3, TimeUnit.SECONDS))
                    return
                }
                SystemClock.sleep(150)
            }
            throw AssertionError("Processing dialog did not expose its metrics and cancel action")
        }
    }
}
