package li.gkd.app.subscription

import li.gkd.app.appScope
import li.gkd.app.settings.SettingsRepository.settings
import li.gkd.app.ui.option.UpdateTimeOption
import li.gkd.app.util.launchLogged

private val refreshLock = Any()
private var nextUpdateSubsTime = 0L
private var autoRefreshPending = false

fun refreshSubscriptionsOnLauncher() {
    val interval = settings.value.updateSubsInterval
    if (interval <= 0) return
    val currentTime =
        synchronized(refreshLock) {
            val now = System.currentTimeMillis()
            if (autoRefreshPending || now < nextUpdateSubsTime) return
            autoRefreshPending = true
            now
        }
    appScope.launchLogged {
        var nextTime: Long? = null
        try {
            val result = SubscriptionRepository.refresh()
            if (result !is SubscriptionResult.Busy) {
                nextTime =
                    currentTime +
                        if (
                            result is SubscriptionResult.Failure &&
                                result.reason == SubscriptionResult.FailureReason.NetworkUnavailable
                        ) {
                            5 * 60_000L
                        } else {
                            interval.coerceAtLeast(UpdateTimeOption.Everyday.value)
                        }
            }
        } finally {
            synchronized(refreshLock) {
                if (nextTime != null) {
                    nextUpdateSubsTime = nextTime
                }
                autoRefreshPending = false
            }
        }
    }
}
