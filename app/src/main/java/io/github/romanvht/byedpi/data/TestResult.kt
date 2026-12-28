package io.github.romanvht.byedpi.data

data class StrategyResult(
    val command: String,
    var successCount: Int = 0,
    var totalRequests: Int = 0,
    var currentProgress: Int = 0,
    var isCompleted: Boolean = false,
    val siteResults: MutableList<SiteResult> = mutableListOf(),
    var isExpanded: Boolean = false,
    val coverageRevision: Int? = null
) {
    val successPercentage: Int
        get() = if (totalRequests > 0) (successCount * 100) / totalRequests else 0

    val responseTimeMs: Long?
        get() = siteResults.mapNotNull { it.responseTimeMs }.median()

    val respondingTargets: Int? get() =
        if (coverageRevision == NoirTestScope.COVERAGE_REVISION && siteResults.isNotEmpty() && siteResults.all { it.httpCodes != null })
            siteResults.count { !it.httpCodes.isNullOrEmpty() } else null

    /** Partial manual recommendation is based only on actual, comparable completed runs.
     * A successful HTTP response is not a successful functional test. */
    companion object {
        fun bestObserved(results: List<StrategyResult>): StrategyResult? {
            if (results.isEmpty() || results.any { !it.isCompleted || it.coverageRevision != NoirTestScope.COVERAGE_REVISION }) return null
            val rows = results.filter { it.coverageRevision == NoirTestScope.COVERAGE_REVISION &&
                it.totalRequests > 0 && it.currentProgress == it.totalRequests && it.siteResults.all { site -> site.httpCodes != null } }
            if (rows.isEmpty()) return null
            val reference = rows.first().siteResults.map { it.site to it.totalCount }.toMap()
            if (reference.isEmpty() || rows.any { row ->
                    row.siteResults.size != reference.size ||
                    row.siteResults.map { it.site to it.totalCount }.toMap() != reference ||
                    row.siteResults.sumOf { it.totalCount } != row.totalRequests ||
                    row.siteResults.sumOf { it.successCount } != row.successCount ||
                    row.siteResults.any { site -> site.totalCount <= 0 || site.successCount !in 0..site.totalCount ||
                        site.httpCodes.orEmpty().any { it !in 100..599 } }
                }) return null
            return rows.filter { it.successCount > 0 && (it.respondingTargets ?: 0) > 0 }
                .minWithOrNull(compareByDescending<StrategyResult> { it.successPercentage }
                    .thenByDescending { it.respondingTargets ?: 0 }
                    .thenBy(nullsLast()) { it.responseTimeMs })
        }

        /** Recommend only a completed, comparable set of actual tests. Every requested
         * endpoint/request must succeed for the selected command. No automatic reconnect. */
        fun bestVerified(results: List<StrategyResult>): StrategyResult? {
            if (results.isEmpty() || results.any { !it.isCompleted || it.totalRequests <= 0 }) return null
            val reference = results.first().siteResults.map { it.site to it.totalCount }.toMap()
            if (reference.isEmpty()) return null
            if (results.any { row ->
                    row.siteResults.map { it.site to it.totalCount }.toMap() != reference ||
                        row.siteResults.size != reference.size ||
                        row.siteResults.sumOf { it.totalCount } != row.totalRequests
                }) return null
            return results.filter { row ->
                row.successCount == row.totalRequests &&
                    row.siteResults.all { it.totalCount > 0 && it.successCount == it.totalCount }
            }.minWithOrNull(ORDER)
        }

        val ORDER: Comparator<StrategyResult> = compareByDescending<StrategyResult> { it.isCompleted }
            .thenByDescending { it.successPercentage }
            .thenByDescending { it.successCount }
            .thenBy(nullsLast()) { it.responseTimeMs }
    }
}

data class SiteResult(
    val site: String,
    val successCount: Int,
    val totalCount: Int,
    val responseTimeMs: Long? = null,
    val httpCodes: List<Int>? = null
)

fun List<Long>.median(): Long? {
    if (isEmpty()) return null
    val sorted = sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
}
