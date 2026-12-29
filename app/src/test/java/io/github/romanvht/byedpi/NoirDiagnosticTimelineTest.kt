package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.*
import org.junit.Assert.*
import org.junit.Test

class NoirDiagnosticTimelineTest {
    private val service = NoirService.DISCORD
    private val slot = NoirDiagnosticSlot.A
    private val route = NoirDiagnosticRouteKind.DIRECT
    private val targets = NoirServiceDiagnostics.targets(service)
    private fun rows() = targets.map {
        NoirServiceResult(it, if (it.websocket) "ws-ok" else "ok", if (it.websocket) 101 else 200, 125)
    }
    private fun record(time: Long, rows: List<NoirServiceResult> = rows(), label: NoirDiagnosticSlot = slot) =
        NoirDiagnosticHistory.create(service, label, route, rows, time)!!

    @Test fun boundedRoundTripKeepsMostRecentFiveFullChecks() {
        val series = (1L..8L).fold(emptyList<NoirDiagnosticSnapshot>()) { acc, time -> NoirDiagnosticTimeline.append(acc, record(time)) }
        assertEquals(listOf(4L, 5L, 6L, 7L, 8L), series.map { it.checkedAtMs })
        assertEquals(series, NoirDiagnosticTimeline.decode(NoirDiagnosticTimeline.encode(series), service, slot))
        assertTrue(NoirDiagnosticTimeline.decode(NoirDiagnosticTimeline.encode(series), service, NoirDiagnosticSlot.B).isEmpty())
        assertTrue(NoirDiagnosticTimeline.decode("x".repeat(50000), service, slot).isEmpty())
        assertEquals(series, NoirDiagnosticTimeline.append(series, record(8)))
    }

    @Test fun notAttemptedIsNotNetworkFailureAndHttpErrorStillResponds() {
        val sample = rows().mapIndexed { i, row -> when (i) {
            0 -> row.copy(status = "restricted", httpStatus = null, elapsedMs = 0)
            1 -> row.copy(status = "worker-busy", httpStatus = null, elapsedMs = 0)
            2 -> row.copy(status = "ws-rejected", httpStatus = 403, elapsedMs = 300)
            3 -> row.copy(status = "http-error", httpStatus = 404, elapsedMs = 60)
            4 -> row.copy(status = "timeout", httpStatus = null, elapsedMs = 7000)
            else -> row
        } }
        val m = NoirDiagnosticTimeline.summarize(record(1, sample))
        assertEquals(targets.size-2, m.tested)
        assertEquals(2, m.notTested)
        assertEquals(1, m.failed)
        assertEquals(targets.size-3, m.responses)
        assertEquals(125L, m.medianResponseMs)
        assertEquals(NoirDiagnosticTimeline.Outcome.NOT_TESTED, NoirDiagnosticTimeline.outcome(sample[0]))
        assertEquals(NoirDiagnosticTimeline.Outcome.HTTP_ERROR, NoirDiagnosticTimeline.outcome(sample[3]))
        assertEquals(NoirDiagnosticTimeline.Outcome.WEBSOCKET_REJECTED, NoirDiagnosticTimeline.outcome(sample[2]))
    }

    @Test fun noRespondingTargetsProduceNoMedianAndRetriesAreExcluded() {
        val failed = record(1, rows().map { it.copy(status = "timeout", httpStatus = null) })
        assertNull(NoirDiagnosticTimeline.summarize(failed).medianResponseMs)
        val merged = NoirDiagnosticHistory.mergeRetry(failed, rows(), 2)!!
        assertThrows(IllegalArgumentException::class.java) { NoirDiagnosticTimeline.append(emptyList(), merged) }
        assertTrue(NoirDiagnosticTimeline.decode(NoirDiagnosticHistory.encode(merged), service, slot).isEmpty())
    }

    @Test fun resultFiltersDoNotMutateFullSnapshotOrCountSkippedAsFailure() {
        val outcomes = listOf("ok", "ws-ok", "http-error", "ws-rejected", "timeout",
            "restricted", "worker-busy", "protocol-error", "unknown")
        val observations = outcomes.mapIndexed { i, status ->
            NoirDiagnosticObservation(NoirServiceResult(targets[i], status), 1)
        }
        fun filtered(filter: NoirDiagnosticTimeline.DetailFilter) =
            NoirDiagnosticTimeline.filterDetails(observations, filter).map { it.result.status }
        assertEquals(outcomes, filtered(NoirDiagnosticTimeline.DetailFilter.ALL))
        assertEquals(listOf("ok", "ws-ok"), filtered(NoirDiagnosticTimeline.DetailFilter.SUCCESSFUL))
        assertEquals(listOf("http-error", "ws-rejected", "timeout", "protocol-error", "unknown"),
            filtered(NoirDiagnosticTimeline.DetailFilter.ATTENTION))
        assertEquals(listOf("restricted", "worker-busy"), filtered(NoirDiagnosticTimeline.DetailFilter.SKIPPED))
        assertTrue(NoirDiagnosticTimeline.filterDetails(emptyList(), NoirDiagnosticTimeline.DetailFilter.ALL).isEmpty())
        assertEquals(outcomes, observations.map { it.result.status })
    }

    @Test fun shortSummaryUsesOnlyFullSelectedSlotAndAggregateCounts() {
        val sample = rows().mapIndexed { i, row -> when (i) {
            0 -> row.copy(status = "restricted", httpStatus = null, elapsedMs = 0)
            1 -> row.copy(status = "timeout", httpStatus = null, elapsedMs = 7000)
            2 -> row.copy(status = "ws-rejected", httpStatus = 403, elapsedMs = 300)
            3 -> row.copy(status = "http-error", httpStatus = 404, elapsedMs = 60)
            else -> row
        } }
        val full = record(1, sample)
        val otherSlot = record(2, rows(), NoirDiagnosticSlot.B)
        val failed = record(1, rows().map { it.copy(status = "timeout", httpStatus = null) })
        val retry = NoirDiagnosticHistory.mergeRetry(failed, rows(), 2)!!
        val result = NoirDiagnosticTimeline.shortSummaries(listOf(retry, otherSlot, full), NoirDiagnosticSlot.A)
        assertEquals(listOf(NoirDiagnosticTimeline.ShortSummary(service, targets.size, targets.size - 2,
            targets.size - 4, 1, 1)), result)
        assertTrue(NoirDiagnosticTimeline.shortSummaries(listOf(retry, otherSlot), NoirDiagnosticSlot.A).isEmpty())
        assertFalse(result.toString().contains("DIRECT"))
        assertFalse(result.toString().contains("https://"))
    }
}
