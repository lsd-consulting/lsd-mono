package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.report.ReportJsonMapper
import io.github.lsdconsulting.lsd.mono.jvm.report.ReportSink
import java.nio.file.Path

/**
 * Writes the reports of one [LsdContext]: completes what is still running for a report, takes its
 * completed scenarios out of [reports], maps them to the report shape and hands them to the [sink], and
 * keeps the index of what was written.
 *
 * **Locking:** a report's scenarios are taken under the report [lock], after waiting there for any of
 * them still being completed ([ScenarioLifecycle.awaitCompletionsLocked]). Mapping and writing happen
 * with the lock released.
 */
internal class ReportAssembler(
    private val lock: ReportLock,
    private val scenarios: ScenarioRegistry,
    private val reports: CompletedReports,
    private val lifecycle: ScenarioLifecycle,
    private val app: AppMode,
    private val listeners: ScenarioListeners,
    private val sink: ReportSink,
    private val mapper: ReportJsonMapper,
    /** Where reports go: asked on each write, so tests can point a long-lived context at a TempDir. */
    private val outputDirectory: () -> Path,
) {
    /**
     * Write the scenarios completed for [reportKey] (the default report when null) and forget them.
     * Those still running that [stillRunningInclude] picks are completed first, titled by
     * [stillRunningTitle] or their key. Null only for the app run's report when there is nothing in it.
     */
    fun write(
        title: String,
        reportKey: String?,
        source: String,
        fileTitle: String = title,
        stillRunningTitle: (LsdScenario) -> String? = { null },
        stillRunningInclude: (LsdScenario) -> Boolean = { true },
    ): ReportFiles? {
        lifecycle.completeStillRunning(title, reportKey, stillRunningTitle, stillRunningInclude)
        val taken =
            synchronized(lock) {
                lifecycle.awaitCompletionsLocked(reportKey)
                // Writing a report has always dropped captures that no scenario was completed for.
                // Keep that when nothing is running, but say so.
                if (reportKey == null || scenarios.isEmpty()) lifecycle.dropStrayCaptures(title)
                // An app run whose scenarios were all discarded, or forgotten by clear(), has nothing to write.
                if (reportKey == AppMode.REPORT_KEY && !reports.has(reportKey)) return null
                val dropped = reports.takeDropped(reportKey)
                val kept = reports.take(reportKey)
                if (dropped.total > 0 && reportKey == AppMode.REPORT_KEY) {
                    listOf(app.droppedNote(dropped.total, app.maxScenarios, dropped.background)) + kept
                } else {
                    kept
                }
            }
        val report = mapper.toReportJson(title, taken, source)
        val written = sink.writeReport(report = report, outputDir = outputDirectory(), reportKey = reportKey, fileTitle = fileTitle)
        reports.written(written)
        listeners.broadcast { it.written(reportKey) }
        return ReportFiles(diagramHtml = written.diagramHtml, reportJson = written.reportJson)
    }

    /** Write `index.html` listing every report in the output directory, including other JVMs'. */
    fun createIndex(): Path = sink.writeIndex(outputDirectory(), reports.writtenSoFar())

    /** The key of a new `report { }` block titled [title]; [close] releases it. */
    fun open(title: String): String = reports.open(title)

    fun close(key: String) = reports.close(key)
}
