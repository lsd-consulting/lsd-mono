package io.github.lsdconsulting.lsd.mono.jvm.report

import io.github.lsdconsulting.lsd.mono.report.html.ReportFiles
import io.github.lsdconsulting.lsd.mono.report.html.ReportWriter
import io.github.lsdconsulting.lsd.mono.report.model.ReportJson
import java.nio.file.Path

/**
 * Where an [io.github.lsdconsulting.lsd.mono.jvm.LsdContext] writes a finished report, and the index
 * of the reports in a directory. The context hands it the report as the wire model has it and keeps
 * what it returns for the index, so another output (a JSON-only writer, say) is another sink.
 */
internal interface ReportSink {
    /** Writes [report] into [outputDir], under file names made from [fileTitle] and [reportKey]. */
    fun writeReport(
        report: ReportJson,
        outputDir: Path,
        reportKey: String?,
        fileTitle: String,
    ): WrittenReport

    /** Writes the index of [outputDir], listing [written] and whatever else the sink finds there; returns its path. */
    fun writeIndex(
        outputDir: Path,
        written: List<WrittenReport>,
    ): Path
}

/**
 * A report a [ReportSink] wrote: the page to open and the data file, and [record], the sink's own
 * note of it, which it is handed back in [ReportSink.writeIndex].
 */
internal class WrittenReport(
    val diagramHtml: Path,
    val reportJson: Path,
    val record: Any? = null,
)

/**
 * The HTML report: the interactive diagram page, the JSON data, and an index page. [writer] is
 * asked for each call, so the settings the properties give are read as they are now.
 */
internal class HtmlReportSink(
    private val writer: () -> ReportWriter = ::reportWriter,
) : ReportSink {
    override fun writeReport(
        report: ReportJson,
        outputDir: Path,
        reportKey: String?,
        fileTitle: String,
    ): WrittenReport {
        val files = writer().writeReport(report = report, outputDir = outputDir, reportKey = reportKey, fileTitle = fileTitle)
        return WrittenReport(files.diagramHtml, files.reportJson, record = files)
    }

    override fun writeIndex(
        outputDir: Path,
        written: List<WrittenReport>,
    ): Path = writer().writeIndex(outputDir, written.mapNotNull { it.record as? ReportFiles })
}
