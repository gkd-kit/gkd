package li.gkd.app.matching.input

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import li.gkd.app.matching.diagnostics.MatchDiagnostics

class MatchInputsTest {
    @Test
    fun repeatedTaskObservationsKeepPendingDeadlineAndConfirmedPage() {
        val app = ForegroundIdentity("app", "Main")
        val reducer = MatchInputReducer(ForegroundIdentity("launcher", "Home"))
        val policy = MatchTimingPolicy()
        fun task(time: Long) =
            reducer.accept(
                MatchInput.Foreground(ForegroundSource.TaskStack, app),
                policy,
                time,
                null,
            )
        assertTrue(task(100).cancelWork)
        assertFalse(task(110).cancelWork)
        assertFalse(task(500).cancelWork)
        assertEquals(100L, reducer.checkpoint(0, 500).foreground.pendingSince)
        val confirmed =
            reducer.accept(
                MatchInput.Foreground(ForegroundSource.Nodes, ForegroundIdentity("app")),
                policy,
                510,
                null,
            )
        assertTrue(checkNotNull(confirmed.foreground).changed)
        val repeated = task(520)
        assertFalse(repeated.cancelWork)
        assertFalse(checkNotNull(repeated.foreground).changed)
        assertEquals(null, repeated.foreground.pending)
        assertEquals(app, repeated.foreground.confirmed)
    }

    @Test
    fun returningToSearchAfterVideoAcceptsPreviouslyObservedTask() {
        val search = ForegroundIdentity("bili", "Search")
        val video = ForegroundIdentity("bili", "Video")
        val reducer = MatchInputReducer(search)
        val policy = MatchTimingPolicy()
        fun observe(source: ForegroundSource, value: ForegroundIdentity, time: Long) =
            reducer.accept(MatchInput.Foreground(source, value), policy, time, null)
        assertFalse(observe(ForegroundSource.TaskStack, search, 100).cancelWork)
        observe(ForegroundSource.Accessibility, video, 200)
        observe(ForegroundSource.Nodes, ForegroundIdentity("bili"), 210)
        // The remembered task still says Search, but the confirmed page is now Video.
        val returning = observe(ForegroundSource.TaskStack, search, 13000)
        assertTrue(returning.cancelWork)
        assertEquals(video, checkNotNull(returning.foreground).confirmed)
        assertEquals(search, returning.foreground.pending)
        assertFalse(observe(ForegroundSource.TaskStack, search, 13010).cancelWork)
        val confirmed = observe(ForegroundSource.Nodes, ForegroundIdentity("bili"), 13020)
        assertEquals(search, checkNotNull(confirmed.foreground).confirmed)
        assertTrue(confirmed.foreground.changed)
        assertFalse(confirmed.foreground.appReentered)
    }

    private fun MatchInputReducer.acceptRecord(record: MatchInputRecord) =
        accept(record.input, record.policy, record.receivedAtMillis, record.sourceTimeMillis)

    @Test
    fun activeRootDiscardsLateLauncherEventBeforeTimeout() {
        val launcher = ForegroundIdentity("launcher", "Home")
        val app = ForegroundIdentity("app.a", "Main")
        val policy = MatchTimingPolicy()
        val root = MatchInput.Foreground(ForegroundSource.Nodes, app, windowId = 20)
        val records =
            listOf(
                MatchInputRecord(
                    1,
                    100,
                    null,
                    policy,
                    MatchInput.Foreground(ForegroundSource.TaskStack, app),
                ),
                MatchInputRecord(2, 110, null, policy, root),
                MatchInputRecord(
                    3,
                    200,
                    200,
                    policy,
                    MatchInput.Foreground(ForegroundSource.Accessibility, launcher, windowId = 12),
                ),
                MatchInputRecord(4, 201, null, policy, root),
                MatchInputRecord(
                    5,
                    202,
                    null,
                    policy,
                    root.copy(activeRootLauncherAppId = launcher.appId),
                ),
            )
        val replay = Json.decodeFromString<List<MatchInputRecord>>(Json.encodeToString(records))
        assertEquals(records, replay)
        val reducer = MatchInputReducer(launcher)
        val decisions = replay.map { reducer.acceptRecord(it) }
        assertEquals(app, decisions[1].foreground?.confirmed)
        assertEquals(launcher, decisions[2].foreground?.pending)
        assertTrue(decisions[2].cancelWork)
        // A legacy observation has no active-root evidence and must leave the candidate pending.
        assertEquals(launcher, decisions[3].foreground?.pending)
        val recovered = decisions.last()
        assertEquals("stale_observation_discarded", recovered.reason)
        assertEquals(app, checkNotNull(recovered.foreground).confirmed)
        assertEquals(null, recovered.foreground.pending)
        assertFalse(recovered.foreground.appReentered)
        assertFalse(recovered.cancelWork)
    }

    @Test
    fun returningToLauncherWaitsForItsRootWhenTaskAlsoChanges() {
        val launcher = ForegroundIdentity("launcher", "Home")
        val app = ForegroundIdentity("app.a", "Main")
        val policy = MatchTimingPolicy()
        val reducer = MatchInputReducer(app)
        fun observe(source: ForegroundSource, identity: ForegroundIdentity, time: Long) =
            reducer.accept(MatchInput.Foreground(source, identity), policy, time, null)

        observe(ForegroundSource.TaskStack, app, 100)
        observe(ForegroundSource.Accessibility, launcher, 200)
        observe(ForegroundSource.TaskStack, launcher, 201)
        val oldRoot =
            reducer.accept(
                MatchInput.Foreground(ForegroundSource.Nodes, app, 20, launcher.appId),
                policy,
                202,
                null,
            )
        assertEquals(launcher, oldRoot.foreground?.pending)
        assertEquals(app, oldRoot.foreground?.confirmed)

        val launcherRoot =
            reducer.accept(
                MatchInput.Foreground(ForegroundSource.Nodes, launcher, 12, launcher.appId),
                policy,
                203,
                null,
            )
        assertEquals(launcher, checkNotNull(launcherRoot.foreground).confirmed)
        assertEquals(null, launcherRoot.foreground.pending)
        assertTrue(launcherRoot.cancelWork)
    }

    @Test
    fun taskMatchingConfirmedActivityStillReplacesConflictingPendingActivity() {
        val search = ForegroundIdentity("bili", "Search")
        val reducer = MatchInputReducer(search)
        val policy = MatchTimingPolicy()
        reducer.accept(
            MatchInput.Foreground(ForegroundSource.TaskStack, ForegroundIdentity("bili", "Video")),
            policy,
            100,
            null,
        )
        val returning =
            reducer.accept(
                MatchInput.Foreground(ForegroundSource.TaskStack, search),
                policy,
                200,
                null,
            )
        assertTrue(returning.cancelWork)
        assertEquals(search, checkNotNull(returning.foreground).pending)
        assertEquals(200L, reducer.checkpoint(0, 200).foreground.pendingSince)
        val confirmed =
            reducer.accept(
                MatchInput.Foreground(ForegroundSource.Nodes, ForegroundIdentity("bili")),
                policy,
                210,
                null,
            )
        assertEquals(null, checkNotNull(confirmed.foreground).pending)
        assertFalse(confirmed.foreground.changed)
        assertFalse(confirmed.foreground.appReentered)
    }

    @Test
    fun returningToTheSameActivityInvalidatesOldReadsBeforeNodeConfirmation() {
        for (source in listOf(ForegroundSource.Accessibility, ForegroundSource.TaskStack)) {
            val app = ForegroundIdentity("video", "Splash")
            val reducer = MatchInputReducer(app)
            val policy = MatchTimingPolicy()
            fun observe(sequence: Long, from: ForegroundSource, identity: ForegroundIdentity) =
                reducer.acceptRecord(
                    MatchInputRecord(
                        sequence,
                        sequence * 100,
                        null,
                        policy,
                        MatchInput.Foreground(from, identity),
                    ),
                )
            assertTrue(observe(1, source, ForegroundIdentity("launcher", "Home")).cancelWork)
            assertTrue(observe(2, source, app).cancelWork)
            assertFalse(observe(3, source, app).cancelWork)
            val confirmed = observe(4, ForegroundSource.Nodes, ForegroundIdentity("video"))
            assertTrue(confirmed.cancelWork)
            assertTrue(checkNotNull(confirmed.foreground).appReentered)
        }
    }

    @Test
    fun sameAppActivityTransitionAndLateTaskTimeout() {
        val initial = ForegroundIdentity("app.a", "First")
        val reducer = MatchInputReducer(initial)
        val policy = MatchTimingPolicy(foregroundRetryMillis = 10, foregroundWaitMillis = 100)
        fun record(
            sequence: Long,
            time: Long,
            source: ForegroundSource,
            app: String,
            activity: String? = null,
        ) =
            MatchInputRecord(
                sequence,
                time,
                null,
                policy,
                MatchInput.Foreground(source, ForegroundIdentity(app, activity)),
            )
        val records =
            listOf(
                record(1, 10, ForegroundSource.Accessibility, "app.a", "Second"),
                record(2, 20, ForegroundSource.Nodes, "app.a"),
                record(3, 30, ForegroundSource.TaskStack, "old.app", "Old"),
                record(4, 140, ForegroundSource.Nodes, "app.a"),
            )
        val results = records.map { reducer.acceptRecord(it) }
        assertEquals(ForegroundIdentity("app.a", "Second"), results[1].foreground?.confirmed)
        assertEquals("stale_observation_discarded", results.last().reason)
        assertEquals(ForegroundIdentity("app.a", "Second"), results.last().foreground?.confirmed)
    }

    @Test
    fun diagnosticsCaptureCheckpointOnlyWhenEnabledAndMarkTruncation() {
        var clock = 0L
        val diagnostics = MatchDiagnostics()
        val stream =
            MatchInputStream(
                ForegroundIdentity("app.a"),
                { clock++ },
                { diagnostics.enabled },
                diagnostics::recordInput,
            )
        stream.accept(MatchInput.ServiceChanged, MatchTimingPolicy())
        assertEquals(null, diagnostics.state.value)
        val session = diagnostics.start(MatchTimingPolicy(), capacity = 10)
        repeat(12) { stream.accept(MatchInput.Screen(true), MatchTimingPolicy()) }
        val (state, events) = diagnostics.export(session.id)
        assertEquals(1L, state.inputCheckpoint?.sequence)
        assertEquals(2L, state.dropped)
        assertEquals(10, events.size)
        diagnostics.stop(session.id)
        stream.accept(MatchInput.Screen(false), MatchTimingPolicy())
        assertEquals(events, diagnostics.export(session.id).events)
    }

    private val context = MatchEventContext(true, "self", true, "ime", "app.a", 10000, 10000)

    @Test
    fun delayedWindowStateSurvivesNewerContentButNotNewerWindowState() {
        val reducer = MatchInputReducer(ForegroundIdentity("app.a"))
        val policy = MatchTimingPolicy()
        val window =
            event().copy(key = MatchEventKey(MatchEventKind.WindowState, "app.a", "Search"))
        assertTrue(reducer.accept(event(), policy, 100, 300).accepted)
        assertTrue(reducer.accept(window, policy, 200, 200).accepted)
        assertEquals(300L, reducer.checkpoint(0, 200).lastEventSourceTime)
        assertEquals(200L, reducer.checkpoint(0, 200).lastWindowSourceTime)
        assertFalse(reducer.accept(window, policy, 300, 190).accepted)
        assertFalse(reducer.accept(event(), policy, 400, 290).accepted)
        assertTrue(reducer.accept(window, policy, 500, 400).accepted)
        reducer.accept(MatchInput.ServiceChanged, policy, 600, null)
        assertTrue(reducer.accept(window, policy, 700, 10).accepted)
    }

    @Test
    fun platformEventPathPreservesDecisionsAndCaptureAcrossDiagnosticToggles() {
        var now = 1000L
        var capturing = false
        val expected =
            mutableListOf<Triple<MatchInputCheckpoint, MatchInputRecord, MatchInputDecision>>()
        val actual =
            mutableListOf<Triple<MatchInputCheckpoint, MatchInputRecord, MatchInputDecision>>()
        val reference =
            MatchInputStream(
                ForegroundIdentity("app.a"),
                { now },
                { true },
                { before, input, decision ->
                    expected += Triple(before, input, decision)
                },
            )
        val platform =
            MatchInputStream(
                ForegroundIdentity("app.a"),
                { now },
                { capturing },
                { before, input, decision ->
                    assertTrue(capturing, "Disabled diagnostics must not emit records")
                    actual += Triple(before, input, decision)
                },
            )
        val inputs =
            listOf(
                event("self") to 1L,
                event("ime") to 2L,
                event().copy(primaryDisplay = false) to 3L,
                event(context = context.copy(interactive = false)) to 4L,
                event() to 100L,
                event() to 110L,
                event().copy(key = MatchEventKey(MatchEventKind.WindowState, "app.a", "Window")) to
                    90L,
                event().copy(key = MatchEventKey(MatchEventKind.WindowState, "app.a", "Window")) to
                    120L,
                MatchInput.ServiceChanged to null,
                event() to 1L,
                MatchInput.Foreground(
                    ForegroundSource.TaskStack,
                    ForegroundIdentity("app.b", "B"),
                ) to null,
                MatchInput.Screen(false) to null,
            )
        val policy = MatchTimingPolicy()
        inputs.forEachIndexed { index, (input, sourceTime) ->
            now += 10
            capturing = index in 4..6 || index >= 9
            val decision = reference.accept(input, policy, sourceTime)
            if (input is MatchInput.Accessibility) {
                val c = input.context
                assertEquals(
                    decision.accepted,
                    platform.acceptAccessibility(
                        input.key,
                        c.interactive,
                        c.ownAppId,
                        c.ownVisible,
                        c.imeAppId,
                        c.confirmedAppId,
                        c.pageAgeMillis,
                        c.actionAgeMillis,
                        input.primaryDisplay,
                        input.recordCount,
                        input.action,
                        input.fullScreen,
                        policy,
                        sourceTime,
                    ),
                )
            } else assertEquals(decision, platform.accept(input, policy, sourceTime))
            assertEquals(reference.foregroundSnapshot(), platform.foregroundSnapshot())
            if (capturing) assertEquals(expected.last(), actual.last())
        }
        assertEquals(
            listOf(
                "own_app_event",
                "input_method_event",
                "secondary_display",
                "screen_off_content",
                "event_accepted",
                "content_merged",
                "event_accepted",
                "event_accepted",
                "service_changed",
                "event_accepted",
                "awaiting_nodes",
                "screen_off",
            ),
            expected.map { it.third.reason },
        )
        assertEquals(listOf(5L, 6L, 7L, 10L, 11L, 12L), actual.map { it.second.sequence })
        val records = actual.map { it.second }
        assertEquals(
            records,
            Json.decodeFromString<List<MatchInputRecord>>(Json.encodeToString(records)),
        )
    }

    private fun event(app: String = "app.a", context: MatchEventContext = this.context) =
        MatchInput.Accessibility(MatchEventKey(MatchEventKind.Content, app, "Window"), context)

    @Test
    fun diagnosticSnapshotKeepsPreCaptureTimingAndPendingForegroundWithoutRestoringExecution() {
        var now = 1000L
        val diagnostics = MatchDiagnostics()
        val stream =
            MatchInputStream(
                ForegroundIdentity("app.a"),
                { now },
                { diagnostics.enabled },
                diagnostics::recordInput,
            )
        val policy = MatchTimingPolicy()
        now += 10
        stream.accept(event(), policy, 500)
        now += 10
        stream.accept(
            MatchInput.Foreground(ForegroundSource.TaskStack, ForegroundIdentity("app.b", "B")),
            policy,
        )
        val session = diagnostics.start(policy)
        now += 10
        stream.accept(MatchInput.Screen(true), policy)
        val before = checkNotNull(diagnostics.export(session.id).session.inputCheckpoint)
        assertEquals(2L, before.sequence)
        assertEquals(20L, before.receivedAtMillis)
        assertEquals(10L, before.lastContentAt)
        assertEquals(500L, before.lastEventSourceTime)
        assertEquals(ForegroundIdentity("app.b", "B"), before.foreground.pending)
        assertEquals(
            before,
            Json.decodeFromString<MatchInputCheckpoint>(Json.encodeToString(before)),
        )
        now += 10
        stream.accept(
            MatchInput.Foreground(ForegroundSource.Nodes, ForegroundIdentity("app.b")),
            policy,
        )
        assertEquals("app.b", stream.foregroundSnapshot().confirmed.appId)
        assertEquals(before, diagnostics.export(session.id).session.inputCheckpoint)
        assertEquals("app.a", before.foreground.confirmed.appId)
    }

    @Test
    fun diagnosticsPreserveTimingChangesAndClockDomains() {
        var now = 1000L
        val records = mutableListOf<MatchInputRecord>()
        val expected = mutableListOf<MatchInputDecision>()
        val stream =
            MatchInputStream(
                ForegroundIdentity("app.a"),
                { now },
                { true },
                { _, record, result ->
                    records += record
                    expected += result
                },
            )
        var policy = MatchTimingPolicy()
        fun send(input: MatchInput, time: Long? = null) {
            stream.accept(input, policy, time)
        }
        send(event(), 100)
        now += 20
        send(event(), 110)
        policy = policy.copy(contentMergeMillis = 10)
        send(event(), 120)
        now += 20
        send(event(), 90)
        send(
            MatchInput.Foreground(ForegroundSource.TaskStack, ForegroundIdentity("app.b", "B")),
            999999,
        )
        send(MatchInput.Foreground(ForegroundSource.Nodes, ForegroundIdentity("app.b")), -50)
        send(MatchInput.Screen(false))
        send(event(context = context.copy(interactive = false)), 130)
        send(MatchInput.ServiceChanged)
        send(event(), 1)
        assertEquals(
            records,
            Json.decodeFromString<List<MatchInputRecord>>(Json.encodeToString(records)),
        )
        assertEquals(
            listOf(
                "event_accepted",
                "content_merged",
                "event_accepted",
                "stale_accessibility_event",
                "awaiting_nodes",
                "nodes_confirmed",
                "screen_off",
                "screen_off_content",
                "service_changed",
                "event_accepted",
            ),
            expected.map { it.reason },
        )
        assertTrue(expected[6].cancelWork)
        assertTrue(expected[4].cancelWork)
    }

    @Test
    fun pendingForegroundAndOverlayConfirmationSurviveFurtherInputs() {
        val reducer = MatchInputReducer(ForegroundIdentity("app.a"))
        val policy = MatchTimingPolicy()
        reducer.acceptRecord(
            MatchInputRecord(
                1,
                10,
                null,
                policy,
                MatchInput.Foreground(ForegroundSource.TaskStack, ForegroundIdentity("app.a", "A")),
            ),
        )
        reducer.acceptRecord(
            MatchInputRecord(
                2,
                20,
                null,
                policy,
                MatchInput.Foreground(ForegroundSource.Nodes, ForegroundIdentity("overlay")),
            ),
        )
        val remaining =
            listOf(
                MatchInputRecord(
                    3,
                    120,
                    null,
                    policy,
                    MatchInput.Foreground(ForegroundSource.Nodes, ForegroundIdentity("overlay")),
                ),
                MatchInputRecord(
                    4,
                    130,
                    null,
                    policy,
                    MatchInput.Foreground(
                        ForegroundSource.TaskStack,
                        ForegroundIdentity("app.a", "A"),
                    ),
                ),
            )
        val decisions = remaining.map { reducer.acceptRecord(it) }
        assertEquals("overlay", reducer.foregroundSnapshot().confirmed.appId)
        assertEquals(
            ForegroundDecisionReason.TaskBelowConfirmedSurface,
            reducer.foregroundSnapshot().reason,
        )
        assertFalse(decisions.last().cancelWork)
    }

    @Test
    fun platformFiltersAndBoundedBatchingUseTheSameCommonInputs() {
        val reducer = MatchInputReducer(ForegroundIdentity("app.a"))
        val inputs = listOf(event("self"), event("ime"), event().copy(primaryDisplay = false))
        val results = inputs.mapIndexed { i, input ->
            reducer.acceptRecord(
                MatchInputRecord(i + 1L, i.toLong(), null, MatchTimingPolicy(), input),
            )
        }
        assertEquals(
            listOf("own_app_event", "input_method_event", "secondary_display"),
            results.map { it.reason },
        )
        assertTrue(results.none { it.accepted })
        val dropped = mutableListOf<MatchInput.Accessibility>()
        val overflow = mutableListOf<Pair<MatchInput.Accessibility, Int>>()
        val queue =
            MatchEventQueue<MatchInput.Accessibility>(3, { it.key }, dropped::add) { event, capacity
                ->
                overflow += event to capacity
            }
        val a = event()
        val b = event()
        val c = event()
        val d = event("app.b")
        listOf(a, b, c, d).forEach(queue::offer)
        assertEquals(listOf(a), dropped)
        assertTrue(queue.takeBatch(a).isEmpty())
        assertEquals(listOf(b, c), queue.takeBatch(b))
        queue.clear()
        assertEquals(listOf(a, d), dropped)
        assertEquals(
            listOf(a to 3),
            overflow,
            "Cleanup is not an overflow; dropped references must be released once",
        )
        assertFalse(queue.isNotEmpty())
    }

    @Test
    fun transientTaskBounceDoesNotEmitAppReenteredForSameWindow() {
        val splash = ForegroundIdentity("app.splash", "SplashActivity")
        val chooser = ForegroundIdentity("com.android.intentresolver", "ChooserActivity")
        val policy = MatchTimingPolicy()
        val root = MatchInput.Foreground(ForegroundSource.Nodes, splash, windowId = 22603)
        val records =
            listOf(
                MatchInputRecord(1, 100, null, policy, root),
                MatchInputRecord(
                    2,
                    200,
                    null,
                    policy,
                    MatchInput.Foreground(ForegroundSource.TaskStack, chooser),
                ),
                MatchInputRecord(3, 212, null, policy, root),
                MatchInputRecord(4, 305, null, policy, root),
                MatchInputRecord(
                    5,
                    343,
                    null,
                    policy,
                    MatchInput.Foreground(ForegroundSource.TaskStack, splash),
                ),
                MatchInputRecord(6, 379, null, policy, root),
            )
        val reducer = MatchInputReducer(splash)
        val decisions = records.map { reducer.acceptRecord(it) }
        val confirmed = checkNotNull(decisions.last().foreground)
        assertEquals(ForegroundDecisionReason.NodesConfirmed, confirmed.reason)
        assertFalse(confirmed.appReentered)
        assertFalse(confirmed.changed)
        assertEquals(splash, confirmed.confirmed)
        assertEquals(null, confirmed.pending)
    }
}
