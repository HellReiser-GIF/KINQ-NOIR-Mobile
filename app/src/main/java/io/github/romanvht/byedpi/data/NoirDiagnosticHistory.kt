package io.github.romanvht.byedpi.data

/** User labels for two manual runs. Neither selects nor changes the actual network profile. */
enum class NoirDiagnosticSlot { A, B }
enum class NoirDiagnosticRouteKind { DIRECT, LOCAL_SOCKS }

data class NoirDiagnosticObservation(val result: NoirServiceResult, val observedAtMs: Long)

data class NoirDiagnosticSnapshot(
    val service: NoirService,
    val slot: NoirDiagnosticSlot,
    val route: NoirDiagnosticRouteKind,
    val checkedAtMs: Long,
    val observations: List<NoirDiagnosticObservation>,
    val retried: Boolean = false,
) {
    val respondingTargets: Int get() = observations.count { it.result.httpStatus != null }
    val respondingHosts: Int get() = observations.filter { it.result.httpStatus != null }.map { it.result.target.host }.distinct().size
    val successfulTransport: Boolean get() = observations.all {
        // Any verified HTTP response is reachability evidence; WSS needs a validated upgrade.
        if (it.result.target.websocket) it.result.status == "ws-ok" else it.result.httpStatus != null
    }
    val retryTargets: List<NoirServiceTarget> get() = observations
        .filter { it.result.httpStatus == null && it.result.status != "restricted" }
        .map { it.result.target }
}

/** Strict bounded codec: never persists network addresses, raw config, URLs or exception text. */
object NoirDiagnosticHistory {
    private const val VERSION = "1"
    private const val MAX_RECORD_CHARS = 8192
    private val noCodeStatuses = setOf("dns-error", "tls-error", "timeout", "restricted",
        "protocol-error", "network-error", "connection-refused", "no-route", "worker-busy")

    private fun valid(row: NoirServiceResult): Boolean {
        val code = row.httpStatus
        val time = row.elapsedMs
        if (time != null && time !in 0L..60000L) return false
        if (code == null) return row.status in noCodeStatuses
        if (code !in 100..599) return false
        return if (row.target.websocket) {
            (row.status == "ws-ok" && code == 101) || row.status == "ws-rejected"
        } else {
            if (code in 200..399) row.status == "ok" else row.status == "http-error"
        }
    }

    private fun canonical(snapshot: NoirDiagnosticSnapshot): Boolean {
        val targets = NoirServiceDiagnostics.targets(snapshot.service)
        return snapshot.checkedAtMs > 0 && snapshot.observations.map { it.result.target } == targets &&
            snapshot.observations.all { it.observedAtMs in 1..snapshot.checkedAtMs && (snapshot.retried || it.observedAtMs == snapshot.checkedAtMs) && valid(it.result) }
    }

    fun create(service: NoirService, slot: NoirDiagnosticSlot, route: NoirDiagnosticRouteKind,
               results: List<NoirServiceResult>, now: Long): NoirDiagnosticSnapshot? {
        val snapshot = NoirDiagnosticSnapshot(service, slot, route, now, results.map { NoirDiagnosticObservation(it, now) })
        return snapshot.takeIf(::canonical)
    }

    /** Keep earlier response evidence (and its timestamp); only replace the explicit retry subset. */
    fun mergeRetry(old: NoirDiagnosticSnapshot, retryResults: List<NoirServiceResult>, now: Long): NoirDiagnosticSnapshot? {
        if (!canonical(old) || now < old.checkedAtMs) return null
        val expected = old.retryTargets
        if (expected.isEmpty() || retryResults.map { it.target } != expected) return null
        val replacement = retryResults.associateBy { it.target.id }
        return old.copy(checkedAtMs = now, retried = true, observations = old.observations.map {
            replacement[it.result.target.id]?.let { row -> NoirDiagnosticObservation(row, now) } ?: it
        }).takeIf(::canonical)
    }

    fun encode(snapshot: NoirDiagnosticSnapshot): String {
        require(canonical(snapshot))
        return buildString {
            append(VERSION).append('|').append(snapshot.service.name).append('|').append(snapshot.slot.name).append('|')
                .append(snapshot.route.name).append('|').append(snapshot.checkedAtMs).append('|').append(if (snapshot.retried) "R" else "F").append('\n')
            for (observation in snapshot.observations) {
                val row = observation.result
                append(row.target.id).append('|').append(row.status).append('|').append(row.httpStatus ?: "-")
                    .append('|').append(row.elapsedMs ?: "-").append('|').append(observation.observedAtMs).append('\n')
            }
        }
    }

    fun decode(raw: String?): NoirDiagnosticSnapshot? {
        if (raw.isNullOrEmpty() || raw.length > MAX_RECORD_CHARS) return null
        return runCatching {
            val lines = raw.trimEnd('\n').split('\n')
            val header = lines.first().split('|')
            require(header.size == 6 && header[0] == VERSION && header[5] in setOf("F", "R"))
            val service = NoirService.valueOf(header[1])
            val slot = NoirDiagnosticSlot.valueOf(header[2])
            val route = NoirDiagnosticRouteKind.valueOf(header[3])
            val time = header[4].toLong()
            val targets = NoirServiceDiagnostics.targets(service)
            require(lines.size == targets.size + 1)
            val observations = targets.zip(lines.drop(1)).map { (target, line) ->
                val row = line.split('|')
                require(row.size == 5 && row[0] == target.id)
                NoirDiagnosticObservation(NoirServiceResult(target, row[1],
                    if (row[2] == "-") null else row[2].toInt(),
                    if (row[3] == "-") null else row[3].toLong()), row[4].toLong())
            }
            NoirDiagnosticSnapshot(service, slot, route, time, observations, header[5] == "R").also { require(canonical(it)) }
        }.getOrNull()
    }

    /** Exact changes in transport result/code, never speed rankings or playback conclusions. */
    fun differences(a: NoirDiagnosticSnapshot, b: NoirDiagnosticSnapshot): List<Pair<NoirServiceResult, NoirServiceResult>> {
        require(canonical(a) && canonical(b) && a.service == b.service && !a.retried && !b.retried)
        return a.observations.zip(b.observations).map { (left, right) -> left.result to right.result }
            .filter { (left, right) -> left.status != right.status || left.httpStatus != right.httpStatus }
    }

    /**
     * User-initiated local export. Contains only finite built-in IDs, route categories, slot labels,
     * outcomes, status codes and bounded elapsed times. No exact times, addresses or raw exceptions.
     */
    fun redactedReport(latest: List<NoirDiagnosticSnapshot>): String {
        require(latest.all(::canonical))
        return buildString {
            appendLine("KINQ NOIR — transport diagnostics (local, redacted)")
            appendLine("A/B are user-assigned comparison labels, not verified profile names.")
            appendLine("HTTP response is transport evidence only; media, login, voice and streams were not tested.")
            for (snapshot in latest.distinctBy { it.service to it.slot }.sortedWith(compareBy({ it.service }, { it.slot }))) {
                appendLine()
                appendLine("${snapshot.service.name} | ${snapshot.slot.name} | ${snapshot.route.name} | ${if (snapshot.retried) "MIXED_TIME_RETRY" else "FULL_CHECK"}")
                for (observation in snapshot.observations) {
                    val row = observation.result
                    appendLine("${row.target.id} | ${row.status} | HTTP ${row.httpStatus ?: "-"} | ${row.elapsedMs ?: "-"} ms")
                }
            }
        }
    }
}
