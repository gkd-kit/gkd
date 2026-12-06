package li.gkd.app.matching.input

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ForegroundTrackerTest {
    @Test
    fun oldWindowCannotConfirmPendingActivityInSamePackage() {
        val video = ForegroundIdentity("bili", "Video")
        val search = ForegroundIdentity("bili", "Search")
        val tracker = ForegroundTracker(video)
        val policy = MatchTimingPolicy()
        tracker.observe(ForegroundSource.TaskStack, search, policy, 100)
        val oldRoot = tracker.observe(ForegroundSource.Nodes, video, policy, 110)
        assertEquals(video, oldRoot.confirmed)
        assertEquals(search, oldRoot.pending)
        assertFalse(oldRoot.changed)
        val newRoot = tracker.observe(ForegroundSource.Nodes, search, policy, 120)
        assertEquals(search, newRoot.confirmed)
        assertNull(newRoot.pending)
        assertTrue(newRoot.changed)
    }

    @Test
    fun knownWindowCanCorrectActivityBeforeTaskCallbackWithoutCreatingAppVisit() {
        val video = ForegroundIdentity("bili", "Video")
        val search = ForegroundIdentity("bili", "Search")
        val tracker = ForegroundTracker(video)
        val policy = MatchTimingPolicy()
        val root = tracker.observe(ForegroundSource.Nodes, search, policy, 100)
        assertEquals(search, root.confirmed)
        assertTrue(root.changed)
        assertFalse(root.appReentered)
        assertFalse(tracker.observe(ForegroundSource.TaskStack, search, policy, 110).changed)
    }

    @Test
    fun leaveAndReturnWithoutIntermediateNodesStartsOneNewVisitInBothModes() {
        // No launcher node is ever returned: accessibility-only and task-stack inputs
        // must both preserve the visit, while waiting for fresh app nodes to act.
        for (source in listOf(ForegroundSource.Accessibility, ForegroundSource.TaskStack)) {
            val app = ForegroundIdentity("video", "Splash")
            val policy = MatchTimingPolicy()
            val tracker = ForegroundTracker(app)
            tracker.observe(source, ForegroundIdentity("launcher", "Home"), policy, 100)
            val returning = tracker.observe(source, app, policy, 200)
            assertEquals(app, returning.pending)
            assertFalse(returning.appReentered)
            val confirmed =
                tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("video"), policy, 210)
            assertTrue(confirmed.appReentered)
            assertEquals(ForegroundDecisionReason.AppReentered, confirmed.reason)
            assertNull(confirmed.pending)
            assertEquals(app, confirmed.confirmed)
            assertFalse(tracker.observe(source, app, policy, 220).appReentered)
            assertFalse(
                tracker
                    .observe(ForegroundSource.Nodes, ForegroundIdentity("video"), policy, 230)
                    .appReentered,
            )
        }
    }

    @Test
    fun activityChangesAndUnconfirmedNodeNoiseDoNotCreateAppVisits() {
        val policy = MatchTimingPolicy()
        for (source in listOf(ForegroundSource.Accessibility, ForegroundSource.TaskStack)) {
            val tracker = ForegroundTracker(ForegroundIdentity("video", "Splash"))
            tracker.observe(source, ForegroundIdentity("video", "Player"), policy, 100)
            tracker.observe(source, ForegroundIdentity("video", "Splash"), policy, 200)
            assertFalse(
                tracker
                    .observe(ForegroundSource.Nodes, ForegroundIdentity("video"), policy, 210)
                    .appReentered,
            )
            tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("noise"), policy, 220)
            tracker.observe(source, ForegroundIdentity("video", "Splash"), policy, 230)
            assertFalse(
                tracker
                    .observe(ForegroundSource.Nodes, ForegroundIdentity("video"), policy, 240)
                    .appReentered,
            )
        }
    }

    @Test
    fun overlayNodesRemainAuthoritativeOverRepeatedUnderlyingTask() {
        // Notification shade/keyguard and launcher feeds must not require package equality.
        for (surface in listOf("com.android.systemui", "launcher.feed")) {
            var time = 0L
            val tracker = ForegroundTracker(ForegroundIdentity("app", "Main"), { time })
            val policy = MatchTimingPolicy()
            val task = ForegroundIdentity("app", "Main")
            tracker.observe(ForegroundSource.TaskStack, task, policy)
            tracker.observe(ForegroundSource.Nodes, ForegroundIdentity(surface), policy)
            time += policy.foregroundRetryMillis
            val overlay =
                tracker.observe(ForegroundSource.Nodes, ForegroundIdentity(surface), policy)
            assertEquals(surface, overlay.confirmed.appId)
            assertEquals(ForegroundDecisionReason.SurfaceConfirmed, overlay.reason)
            val repeatedTask = tracker.observe(ForegroundSource.TaskStack, task, policy)
            assertNull(repeatedTask.pending)
            assertEquals(surface, repeatedTask.confirmed.appId)
            assertEquals(task, repeatedTask.task)
            tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("app"), policy)
            time += policy.foregroundRetryMillis
            val returned =
                tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("app"), policy)
            assertEquals(task, returned.confirmed)
            assertNull(returned.pending)
        }
    }

    @Test
    fun newTaskDuringOverlayStillRequiresCorroboratingNodes() {
        var time = 0L
        val tracker = ForegroundTracker(ForegroundIdentity("app"), { time })
        val policy = MatchTimingPolicy()
        tracker.observe(ForegroundSource.TaskStack, ForegroundIdentity("app"), policy)
        tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("systemui"), policy)
        time += policy.foregroundRetryMillis
        tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("systemui"), policy)
        val task = ForegroundIdentity("other", "Other")
        assertEquals(task, tracker.observe(ForegroundSource.TaskStack, task, policy).pending)
        assertEquals("systemui", tracker.snapshot().confirmed.appId)
        assertEquals(
            task,
            tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("other"), policy).confirmed,
        )
    }

    @Test
    fun taskCallbackDoesNotAuthorizeActionsBeforeNodesCatchUp() {
        var time = 0L
        val tracker = ForegroundTracker(ForegroundIdentity("a"), nowMillis = { time })
        val policy = MatchTimingPolicy()
        assertNotNull(
            tracker
                .observe(ForegroundSource.TaskStack, ForegroundIdentity("b", "B"), policy)
                .pending,
        )
        assertFalse(
            tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("a"), policy).changed,
        )
        time += 100
        val result = tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("b"), policy)
        assertTrue(result.changed)
        assertEquals(ForegroundIdentity("b", "B"), result.confirmed)
        assertNull(result.pending)
    }

    @Test
    fun nodesCanConfirmBeforeCallbackAndLateOldCallbackCannotRollBackImmediately() {
        var time = 0L
        val tracker = ForegroundTracker(ForegroundIdentity("a"), nowMillis = { time })
        val policy = MatchTimingPolicy()
        assertFalse(
            tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("b"), policy).changed,
        )
        time = 100
        assertTrue(tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("b"), policy).changed)
        assertFalse(
            tracker.observe(ForegroundSource.TaskStack, ForegroundIdentity("a"), policy).changed,
        )
        time = 3200
        val result = tracker.observe(ForegroundSource.Nodes, ForegroundIdentity("b"), policy)
        assertEquals("b", result.confirmed.appId)
        assertNull(result.pending)
    }

    @Test
    fun transientTaskBounceWhileConfirmedNodesContinueDoesNotTriggerAppReentry() {
        val splash = ForegroundIdentity("app.splash", "SplashActivity")
        val chooser = ForegroundIdentity("com.android.intentresolver", "ChooserActivity")
        val market = ForegroundIdentity("com.example.market", "WebBridgeActivity")
        val policy = MatchTimingPolicy()
        val tracker = ForegroundTracker(splash)
        assertEquals(
            splash,
            tracker.observe(ForegroundSource.Nodes, splash, policy, 100).confirmed,
        )

        // Two transient TaskStack switches occur while the splash window remains the active root.
        assertEquals(chooser, tracker.observe(ForegroundSource.TaskStack, chooser, policy, 200).pending)
        assertEquals(
            ForegroundDecisionReason.ForegroundConflict,
            tracker.observe(ForegroundSource.Nodes, splash, policy, 212).reason,
        )
        assertEquals(
            ForegroundDecisionReason.ForegroundConflict,
            tracker.observe(ForegroundSource.Nodes, splash, policy, 305).reason,
        )
        assertEquals(
            splash,
            tracker.observe(ForegroundSource.TaskStack, splash, policy, 343).pending,
        )
        val firstReturn = tracker.observe(ForegroundSource.Nodes, splash, policy, 379)
        assertFalse(firstReturn.appReentered)
        assertFalse(firstReturn.changed)
        assertEquals(ForegroundDecisionReason.NodesConfirmed, firstReturn.reason)
        assertNull(firstReturn.pending)

        assertEquals(market, tracker.observe(ForegroundSource.TaskStack, market, policy, 662).pending)
        assertEquals(
            ForegroundDecisionReason.ForegroundConflict,
            tracker.observe(ForegroundSource.Nodes, splash, policy, 674).reason,
        )
        assertEquals(
            splash,
            tracker.observe(ForegroundSource.TaskStack, splash, policy, 755).pending,
        )
        val secondReturn = tracker.observe(ForegroundSource.Nodes, splash, policy, 769)
        assertFalse(secondReturn.appReentered)
        assertFalse(secondReturn.changed)
        assertEquals(ForegroundDecisionReason.NodesConfirmed, secondReturn.reason)
        assertNull(secondReturn.pending)
    }

    @Test
    fun briefTaskBounceBelowRetryWindowWithoutNodesDoesNotTriggerAppReentry() {
        val splash = ForegroundIdentity("app.splash", "SplashActivity")
        val market = ForegroundIdentity("com.example.market", "WebBridgeActivity")
        val policy = MatchTimingPolicy()
        val tracker = ForegroundTracker(splash)
        tracker.observe(ForegroundSource.Nodes, splash, policy, 100)
        tracker.observe(ForegroundSource.TaskStack, market, policy, 200)
        tracker.observe(ForegroundSource.TaskStack, splash, policy, 293)
        val result = tracker.observe(ForegroundSource.Nodes, splash, policy, 310)
        assertFalse(result.appReentered)
        assertFalse(result.changed)
        assertEquals(ForegroundDecisionReason.NodesConfirmed, result.reason)
        assertNull(result.pending)
    }

    @Test
    fun accessibilityCorroboratingPendingTaskAfterEarlyNodesStillStartsNewVisit() {
        val app = ForegroundIdentity("video", "Splash")
        val launcher = ForegroundIdentity("launcher", "Home")
        val policy = MatchTimingPolicy()
        val tracker = ForegroundTracker(app)
        tracker.observe(ForegroundSource.Nodes, app, policy, 100)
        tracker.observe(ForegroundSource.TaskStack, launcher, policy, 200)
        // An early root read before the launcher window appears does not disprove a later window event.
        assertEquals(
            ForegroundDecisionReason.ForegroundConflict,
            tracker.observe(ForegroundSource.Nodes, app, policy, 210).reason,
        )
        tracker.observe(ForegroundSource.Accessibility, launcher, policy, 250)
        tracker.observe(ForegroundSource.TaskStack, app, policy, 350)
        val confirmed = tracker.observe(ForegroundSource.Nodes, app, policy, 360)
        assertTrue(confirmed.appReentered)
        assertEquals(ForegroundDecisionReason.AppReentered, confirmed.reason)
        assertNull(confirmed.pending)
    }
}
