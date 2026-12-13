package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Scenario
import io.github.lsdconsulting.lsd.mono.jvm.report.WrittenReport

/**
 * Report-level state of one [LsdContext]: completed scenarios waiting for their report, the
 * reports written so far (for the index) and the keys of open `report { }` blocks. Every
 * method takes the context's report [lock], the one [ScenarioRegistry] shares.
 */
internal class CompletedReports(
    private val lock: Any,
    /**
     * How many completed scenarios a report keeps. Past it, the oldest to have begun is dropped,
     * but a scenario added as `background` goes first: while any is kept, the oldest of those is
     * dropped, so the others (a request's, say) are kept. Unlimited by default.
     */
    private val limit: (String?) -> Int = { Int.MAX_VALUE },
) {
    private val completed = LinkedHashMap<String?, MutableList<Kept>>()
    private val dropped = HashMap<String?, Dropped>()
    private val written = ArrayList<WrittenReport>()
    private val open = HashSet<String>()

    /** How many scenarios were dropped from a report, and how many of them were background scenarios. */
    class Dropped(val total: Int = 0, val background: Int = 0)

    private class Kept(val order: Long, val scenario: Scenario, val background: Boolean)

    /**
     * Keep [scenario] for the report [reportKey]; [order] is when it began, which the report follows.
     * A [background] scenario is the first to be dropped when the report is over its limit.
     */
    fun add(
        reportKey: String?,
        order: Long,
        scenario: Scenario,
        background: Boolean = false,
    ) {
        synchronized(lock) {
            val kept = completed.getOrPut(reportKey) { ArrayList() }
            kept.add(Kept(order, scenario, background))
            if (kept.size > limit(reportKey)) {
                val drop = kept.filter { it.background }.minByOrNull { it.order } ?: kept.minBy { it.order }
                kept.remove(drop)
                val was = dropped[reportKey] ?: Dropped()
                dropped[reportKey] = Dropped(was.total + 1, was.background + if (drop.background) 1 else 0)
            }
        }
    }

    /** Whether any scenario is kept for [reportKey], or was dropped from it. Does not remove anything. */
    fun has(reportKey: String?): Boolean = synchronized(lock) { completed[reportKey].orEmpty().isNotEmpty() || dropped.containsKey(reportKey) }

    /** How many scenarios [add] dropped from [reportKey] since its last [take]; forgets the count. */
    fun takeDropped(reportKey: String?): Dropped = synchronized(lock) { dropped.remove(reportKey) ?: Dropped() }

    /** Remove and return the scenarios completed for [reportKey], in the order they began. */
    fun take(reportKey: String?): List<Scenario> =
        synchronized(lock) {
            completed
                .remove(reportKey)
                .orEmpty()
                .sortedBy { it.order }
                .map { it.scenario }
        }

    fun written(report: WrittenReport) {
        synchronized(lock) { written.add(report) }
    }

    fun writtenSoFar(): List<WrittenReport> = synchronized(lock) { written.toList() }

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
