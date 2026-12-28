package io.github.romanvht.byedpi.data

/** Summaries of already completed manual checks; no new network activity or profile decisions. */
object NoirDiagnosticTimeline {
    const val CAPACITY = 5
    private const val SEPARATOR = "\n===\n"
    private const val MAX_CHARS = CAPACITY * 8192 + 32

    enum class Outcome { RESPONSE, HTTP_ERROR, WEBSOCKET_REJECTED, NOT_TESTED, DNS, TLS, TIMEOUT, CONNECTION, PROTOCOL, OTHER }

    fun outcome(row: NoirServiceResult): Outcome = when (row.status) {
        "ok", "ws-ok" -> Outcome.RESPONSE
        "http-error" -> Outcome.HTTP_ERROR
        "ws-rejected" -> Outcome.WEBSOCKET_REJECTED
        "restricted", "worker-busy" -> Outcome.NOT_TESTED
        "dns-error" -> Outcome.DNS
        "tls-error" -> Outcome.TLS
        "timeout" -> Outcome.TIMEOUT
        "connection-refused", "no-route" -> Outcome.CONNECTION
        "protocol-error" -> Outcome.PROTOCOL
        else -> Outcome.OTHER
    }

    /** Display-only filter for already collected observations; full snapshots remain unchanged. */
    enum class DetailFilter { ALL, SUCCESSFUL, ATTENTION, SKIPPED }
    fun filterDetails(rows: List<NoirDiagnosticObservation>, filter: DetailFilter): List<NoirDiagnosticObservation> =
        rows.filter { observation ->
            val outcome = outcome(observation.result)
            when (filter) {
                DetailFilter.ALL -> true
                DetailFilter.SUCCESSFUL -> outcome == Outcome.RESPONSE
                DetailFilter.SKIPPED -> outcome == Outcome.NOT_TESTED
                DetailFilter.ATTENTION -> outcome != Outcome.RESPONSE && outcome != Outcome.NOT_TESTED
            }
        }

    /** Shareable projection deliberately contains only finite service labels and aggregate counts. */
    data class ShortSummary(val service: NoirService, val targets: Int, val responses: Int,
        val successful: Int, val noResponse: Int, val skipped: Int)

    fun shortSummaries(records: List<NoirDiagnosticSnapshot>, slot: NoirDiagnosticSlot): List<ShortSummary> =
        NoirService.values().mapNotNull { service ->
            val record = records.firstOrNull { it.service == service && it.slot == slot && !it.retried }
                ?: return@mapNotNull null
            val rows = record.observations.map { it.result }
            if (rows.isEmpty()) return@mapNotNull null
            val skipped = rows.count { outcome(it) == Outcome.NOT_TESTED }
            val replies = rows.count { outcome(it) != Outcome.NOT_TESTED && (it.httpStatus?.let { code -> code in 100..599 } == true) }
            ShortSummary(service, rows.size, replies, rows.count { outcome(it) == Outcome.RESPONSE },
                rows.size - skipped - replies, skipped)
        }

    data class Summary(val tested: Int, val notTested: Int, val responses: Int, val failed: Int, val medianResponseMs: Long?)

    fun summarize(snapshot: NoirDiagnosticSnapshot): Summary {
        val results = snapshot.observations.map { it.result }
        val attempted = results.filter { outcome(it) != Outcome.NOT_TESTED }
        val responses = attempted.filter { it.httpStatus != null }
        val times = responses.mapNotNull { it.elapsedMs }.sorted()
        val median = if (times.isEmpty()) null else if (times.size % 2 == 1) times[times.size / 2]
            else (times[times.size / 2 - 1] + times[times.size / 2]) / 2
        return Summary(attempted.size, results.size - attempted.size, responses.size, attempted.size - responses.size, median)
    }

    fun decode(raw: String?, service: NoirService, slot: NoirDiagnosticSlot): List<NoirDiagnosticSnapshot> {
        if (raw.isNullOrEmpty() || raw.length > MAX_CHARS) return emptyList()
        return raw.split(SEPARATOR).takeLast(CAPACITY).mapNotNull(NoirDiagnosticHistory::decode)
            .filter { it.service == service && it.slot == slot && !it.retried }
    }

    fun append(old: List<NoirDiagnosticSnapshot>, snapshot: NoirDiagnosticSnapshot): List<NoirDiagnosticSnapshot> {
        require(!snapshot.retried)
        require(NoirDiagnosticHistory.decode(NoirDiagnosticHistory.encode(snapshot)) == snapshot)
        return (old.filter { it.service == snapshot.service && it.slot == snapshot.slot && !it.retried } + snapshot)
            .distinct().takeLast(CAPACITY)
    }

    fun encode(records: List<NoirDiagnosticSnapshot>): String {
        require(records.size <= CAPACITY && records.all { !it.retried })
        return records.joinToString(SEPARATOR) { NoirDiagnosticHistory.encode(it) }
    }
}
