package li.gkd.app.matching.query

import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import li.gkd.app.matching.diagnostics.MatchDiagnostics
import li.gkd.app.util.AndroidTarget

/** Cross-user access and a disconnected UiAutomation can make windows temporarily unavailable. */
inline fun <T> readA11yWindow(
    trace: MatchDiagnostics,
    operation: String,
    noinline onUnavailable: ((RuntimeException?) -> Unit)? = null,
    read: () -> T,
): T? {
    val result =
        try {
            trace.observeOperation(operation, block = read)
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            onUnavailable?.invoke(error)
            return null
        } catch (error: IllegalStateException) {
            onUnavailable?.invoke(error)
            return null
        }
    if (result == null) onUnavailable?.invoke(null)
    return result
}

/**
 * Confirms the node belongs to the default display without failing an active root read when window
 * metadata is temporarily unavailable.
 */
fun AccessibilityNodeInfo.isPrimaryDisplay(): Boolean {
    if (!AndroidTarget.R) return true
    val window =
        try {
            window
        } catch (error: CancellationException) {
            throw error
        } catch (_: SecurityException) {
            return false
        } catch (_: IllegalStateException) {
            return false
        } ?: return false
    return try {
        window.displayId == Display.DEFAULT_DISPLAY
    } finally {
        @Suppress("DEPRECATION") window.recycle()
    }
}
