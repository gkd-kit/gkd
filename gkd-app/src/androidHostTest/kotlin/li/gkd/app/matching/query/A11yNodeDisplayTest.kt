package li.gkd.app.matching.query

import android.app.Application
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.robolectric.shadows.ShadowAccessibilityWindowInfo

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [30, 33],
    application = Application::class,
    manifest = Config.NONE,
    shadows =
        [
            A11yNodeDisplayTest.NodeWindowShadow::class,
            A11yNodeDisplayTest.WindowDisplayShadow::class,
        ],
)
class A11yNodeDisplayTest {
    @Test
    fun primaryDisplayRequiresConfirmedDefaultDisplayWindowOnApi30AndAbove() {
        val node = AccessibilityNodeInfo.obtain()
        try {
            val nodeShadow = Shadow.extract<NodeWindowShadow>(node)

            val defaultWindow = AccessibilityWindowInfo.obtain()
            Shadow.extract<WindowDisplayShadow>(defaultWindow).displayIdOverride =
                Display.DEFAULT_DISPLAY
            nodeShadow.windowOverride = defaultWindow
            assertTrue(node.isPrimaryDisplay())

            val secondaryWindow = AccessibilityWindowInfo.obtain()
            Shadow.extract<WindowDisplayShadow>(secondaryWindow).displayIdOverride = 1
            nodeShadow.windowOverride = secondaryWindow
            assertFalse(node.isPrimaryDisplay())

            nodeShadow.windowOverride = null
            assertFalse(node.isPrimaryDisplay())
        } finally {
            node.recycle()
        }
    }

    @Test
    fun unavailableWindowMetadataReturnsFalseWhileCancellationAndFatalErrorsEscape() {
        val node = AccessibilityNodeInfo.obtain()
        try {
            val nodeShadow = Shadow.extract<NodeWindowShadow>(node)
            for (unavailable in
                listOf(
                    SecurityException("cross-user denied"),
                    IllegalStateException("UiAutomation disconnected"),
                )) {
                nodeShadow.windowFailure = unavailable
                assertFalse(node.isPrimaryDisplay())
            }
            for (fatal in
                listOf(
                    CancellationException("stopped"),
                    LinkageError("invalid binding"),
                )) {
                nodeShadow.windowFailure = fatal
                assertSame(fatal, assertThrows(Throwable::class.java) { node.isPrimaryDisplay() })
            }
        } finally {
            node.recycle()
        }
    }

    @Test
    @Config(sdk = [28])
    fun primaryDisplayDoesNotReadWindowBeforeApi30() {
        val node = AccessibilityNodeInfo.obtain()
        try {
            val nodeShadow = Shadow.extract<NodeWindowShadow>(node)
            nodeShadow.windowFailure = AssertionError("getWindow must not be called before API 30")
            assertTrue(node.isPrimaryDisplay())
            assertEquals(0, nodeShadow.windowReads)
        } finally {
            node.recycle()
        }
    }

    @Implements(AccessibilityNodeInfo::class)
    class NodeWindowShadow : ShadowAccessibilityNodeInfo() {
        var windowOverride: AccessibilityWindowInfo? = null
        var windowFailure: Throwable? = null
        var windowReads = 0

        @Implementation
        override fun getWindow(): AccessibilityWindowInfo? {
            windowReads++
            windowFailure?.let { throw it }
            return windowOverride
        }
    }

    @Implements(AccessibilityWindowInfo::class)
    class WindowDisplayShadow : ShadowAccessibilityWindowInfo() {
        var displayIdOverride: Int = Display.DEFAULT_DISPLAY

        @Implementation(minSdk = 30)
        fun getDisplayId(): Int = displayIdOverride
    }
}
