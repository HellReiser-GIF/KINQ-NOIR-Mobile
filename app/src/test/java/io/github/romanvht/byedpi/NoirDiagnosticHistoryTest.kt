package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.*
import org.junit.Assert.*
import org.junit.Test

class NoirDiagnosticHistoryTest {
    private val service = NoirService.DISCORD
    private val targets = NoirServiceDiagnostics.targets(service)
    private fun rows() = targets.map {
        NoirServiceResult(it, if (it.websocket) "ws-ok" else "ok", if (it.websocket) 101 else 200, 125)
    }
    private fun snapshot(rows: List<NoirServiceResult> = rows(), slot: NoirDiagnosticSlot = NoirDiagnosticSlot.A,
                         now: Long = 1000, route: NoirDiagnosticRouteKind = NoirDiagnosticRouteKind.LOCAL_SOCKS) =
        NoirDiagnosticHistory.create(service, slot, route, rows, now)!!

    @Test fun allHttpResponsesAndVerifiedWebsocketAreTransportSuccessOnly() {
        val all = snapshot()
        assertTrue(all.successfulTransport)
        val rows = rows().map { if (!it.target.websocket) it.copy(status = "http-error", httpStatus = 404) else it }
        assertTrue(snapshot(rows).successfulTransport)
        val rejected = rows.map { if (it.target.websocket) it.copy(status = "ws-rejected", httpStatus = 403) else it }
        assertFalse(snapshot(rejected).successfulTransport)
        assertTrue(snapshot(rejected).retryTargets.isEmpty()) // received response: not a no-response retry
    }

    @Test fun retryOnlyNonrespondingFixedTargetsAndRetainOriginalTimes() {
        val rows = rows().mapIndexed { i, row -> when (i) {
            0 -> row.copy(status = "timeout", httpStatus = null)
            1 -> row.copy(status = "restricted", httpStatus = null)
            3 -> row.copy(status = "tls-error", httpStatus = null)
            4 -> row.copy(status = "http-error", httpStatus = 404)
            else -> row
        } }
        val original = snapshot(rows)
        assertEquals(listOf(targets[0], targets[3]), original.retryTargets)
        val merged = NoirDiagnosticHistory.mergeRetry(original, listOf(rows()[0], rows()[3]), 2000)!!
        assertTrue(merged.retried)
        assertEquals(2000L, merged.observations[0].observedAtMs)
        assertEquals(1000L, merged.observations[1].observedAtMs)
        assertEquals(2000L, merged.observations[3].observedAtMs)
        assertEquals(1000L, merged.observations[4].observedAtMs)
        assertEquals(rows[4], merged.observations[4].result)
        assertTrue(merged.retryTargets.isEmpty())
        assertFalse(merged.successfulTransport)
        assertNull(NoirDiagnosticHistory.mergeRetry(original, listOf(rows()[0], rows()[4]), 2000))
        assertNull(NoirDiagnosticHistory.mergeRetry(original, listOf(rows()[3], rows()[0]), 2000))
        assertNull(NoirDiagnosticHistory.mergeRetry(original, listOf(rows()[0], rows()[3]), 999))
    }

    @Test fun completeFixedSetAndTypedStatusesAreRequired() {
        assertNull(NoirDiagnosticHistory.create(service, NoirDiagnosticSlot.A, NoirDiagnosticRouteKind.DIRECT, rows().drop(1), 1000))
        assertNull(NoirDiagnosticHistory.create(service, NoirDiagnosticSlot.A, NoirDiagnosticRouteKind.DIRECT,
            rows().mapIndexed { i, row -> if (i == 0) row.copy(status = "secret=PRIVATE") else row }, 1000))
        assertNull(NoirDiagnosticHistory.create(service, NoirDiagnosticSlot.A, NoirDiagnosticRouteKind.DIRECT,
            rows().mapIndexed { i, row -> if (i == 0) row.copy(status = "ok", httpStatus = null) else row }, 1000))
    }

    @Test fun boundedRoundTripRejectsCorruptNoncanonicalInput() {
        val original = snapshot()
        val encoded = NoirDiagnosticHistory.encode(original)
        assertEquals(original, NoirDiagnosticHistory.decode(encoded))
        assertNull(NoirDiagnosticHistory.decode(encoded.replace("discord-web|", "http://192.168.0.1|")))
        assertNull(NoirDiagnosticHistory.decode(encoded.replace("|ok|200|125|1000", "|secret|200|125|1000")))
        assertNull(NoirDiagnosticHistory.decode(encoded.replace("|ok|200|125|1000", "|ok|200|999999|1000")))
        assertNull(NoirDiagnosticHistory.decode(encoded.replace("|ok|200|125|1000", "|ok|200|125|1001")))
        assertNull(NoirDiagnosticHistory.decode(encoded + "unexpected"))
        assertNull(NoirDiagnosticHistory.decode("x".repeat(8193)))
    }

    @Test fun comparisonDiffersOnlyOnCompleteOriginalOutcomesCodes() {
        val a = snapshot()
        val changed = rows().mapIndexed { i, row -> when (i) {
            0 -> row.copy(elapsedMs = 321)
            1 -> row.copy(status = "http-error", httpStatus = 404)
            else -> row
        } }
        val b = snapshot(changed, NoirDiagnosticSlot.B, 2000, NoirDiagnosticRouteKind.DIRECT)
        assertEquals(listOf(targets[1].id), NoirDiagnosticHistory.differences(a, b).map { it.first.target.id })
        val failed = snapshot(rows().mapIndexed { i, row -> if (i == 0) row.copy(status = "timeout", httpStatus = null) else row })
        val retried = NoirDiagnosticHistory.mergeRetry(failed, listOf(rows()[0]), 3000)!!
        assertThrows(IllegalArgumentException::class.java) { NoirDiagnosticHistory.differences(a, retried) }
    }

    @Test fun exportOmitsPrivatePathRawUrlAddressTimeAndConfig() {
        val original = snapshot(now = 1730000000000L)
        val report = NoirDiagnosticHistory.redactedReport(listOf(original))
        assertTrue(report.contains("DISCORD | A | LOCAL_SOCKS | FULL_CHECK"))
        assertTrue(report.contains("discord-gateway | ws-ok | HTTP 101"))
        assertTrue(report.contains("media, login, voice and streams were not tested"))
        assertFalse(report.contains("1730000000000"))
        assertFalse(report.contains("https://"))
        assertFalse(report.contains("gateway.discord.gg"))
        assertFalse(report.contains("/api/v10/gateway"))
        assertFalse(report.contains("127.0.0.1"))
        assertFalse(report.contains("profile="))
        assertFalse(report.contains("sessionId"))
    }
}
