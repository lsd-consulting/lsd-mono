package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Scenario
import io.github.lsdconsulting.lsd.mono.report.html.ReportFiles

/**
 * Report-level state of one [LsdContext]: completed scenarios waiting for their report, the
 * reports written so far (for the index) and the keys of open `report { }` blocks. Every
 * method takes the context's report [lock], the one [ScenarioRegistry] shares.
 */
internal class CompletedReports(
    private val lock: Any,
    /** How many completed scenarios a report keeps; the oldest to have begun are dropped past it. Unlimited by default. */
    private val limit: (String?) -> Int = { Int.MAX_VALUE },
) {
    private val completed = LinkedHashMap<String?, MutableList<Pair<Long, Scenario>>>()
    private val dropped = HashMap<String?, Int>()
    private val written = ArrayList<ReportFiles>()
    private val open = HashSet<String>()

    /** Keep [scenario] for the report [reportKey]; [order] is when it began, which the report follows. */
    fun add(
        reportKey: String?,
        order: Long,
        scenario: Scenario,
    ) {
        synchronized(lock) {
            val kept = completed.getOrPut(reportKey) { ArrayList() }
            kept.add(order to scenario)
            if (kept.size > limit(reportKey)) {
                kept.remove(kept.minBy { it.first })
                dropped.merge(reportKey, 1, Int::plus)
            }
        }
    }

    /** Whether any scenario is kept for [reportKey], or was dropped from it. Does not remove anything. */
    fun has(reportKey: String?): Boolean = synchronized(lock) { completed[reportKey].orEmpty().isNotEmpty() || dropped.containsKey(reportKey) }

    /** How many scenarios [add] dropped from [reportKey] since its last [take]; forgets the count. */
    fun takeDropped(reportKey: String?): Int = synchronized(lock) { dropped.remove(reportKey) ?: 0 }

    /** Remove and return the scenarios completed for [reportKey], in the order they began. */
    fun take(reportKey: String?): List<Scenario> =
        synchronized(lock) {
            completed
                .remove(reportKey)
                .orEmpty()
                .sortedBy { it.first }
                .map { it.second }
        }

    fun written(report: ReportFiles) {
        synchronized(lock) { written.add(report) }
    }

    fun writtenSoFar(): List<ReportFiles> = synchronized(lock) { written.toList() }

    /**
     * The key of a new `report { }` block: its title, so its file name is the same on every run,
     * with a number added while another open block has the same title. [close] releases it.
     */
    fun open(title: String): String =
        synchronized(lock) {
            generateSequence(1) { it + 1 }
                .map { if (it == 1) title else "$title #$it" }
                .first { open.add(it) }
        }

    fun close(key: String) {
        synchronized(lock) { open.remove(key) }
    }

    /** Forget completed scenarios and written reports. Open blocks keep their keys. */
    fun clear() {
        synchronized(lock) {
            completed.clear()
            dropped.clear()
            written.clear()
        }
    }
}
