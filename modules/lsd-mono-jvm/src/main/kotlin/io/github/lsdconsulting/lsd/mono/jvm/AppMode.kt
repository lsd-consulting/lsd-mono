package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Scenario
import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import java.lang.System.Logger.Level.INFO
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * App mode (#225): a running application, rather than a test, is captured as one report for the
 * whole run, with one scenario per unit of work (a request, say). It is on only when
 * `lsd.mono.app.mode` is true and `lsd.mono.studio.url` is set, so it can never be on by
 * accident in a run that is not pointed at LSD Studio.
 *
 * This holds what is specific to the mode: whether it is on, the report's title (worked out when its
 * first scenario begins, so the file at exit is titled as the Studio stream was), the titles of its
 * running scenarios (so the shutdown can complete them under the name they were given), whether
 * the run is closing, and the note that stands in for scenarios the report no longer keeps.
 * [LsdContext] does the rest.
 */
internal class AppMode(
    private val studioUrl: () -> String? = LsdProperties::studioUrl,
    private val enabled: () -> Boolean = LsdProperties::appMode,
    private val appName: () -> String? = LsdProperties::appName,
    private val mainCommand: () -> String? = { System.getProperty("sun.java.command") },
) {
    private val announced = AtomicBoolean()
    private val titles: MutableMap<LsdScenario, String> = Collections.synchronizedMap(WeakHashMap())

    /** How many scenarios the report keeps; tests lower it. */
    @Volatile
    var maxScenarios: Int = DEFAULT_MAX_SCENARIOS

    /** Guards [open], [closing] and [reportTitle]. */
    private val lock = Any()
    private var open = false
    private var closing = false
    private var reportTitle: String? = null

    /**
     * The report has a scenario, so it is written at exit. Cleared once it is written. It is also
     * what keeps the JVM's shutdown hook registered while Studio is unreachable.
     */
    val reportOpen: Boolean get() = synchronized(lock) { open }

    /** Whether app mode is on now: asked on each use, so a property set later is honoured. */
    fun active(): Boolean = enabled() && !studioUrl().isNullOrBlank()

    /**
     * A scenario titled [title] began: remember its title, and the report's on the first one. False
     * when the run is closing (its report is being written, or has been), so no new scenario.
     */
    fun begun(
        scenario: LsdScenario,
        title: String,
    ): Boolean =
        synchronized(lock) {
            if (closing) return false
            titles[scenario] = title
            if (reportTitle == null) reportTitle = computeTitle()
            open = true
            true
        }

    /** The report's title, as decided when its first scenario began. */
    fun reportTitle(): String = synchronized(lock) { reportTitle } ?: computeTitle()

    /**
     * The run is closing: its report is being written. False if that has already begun or there is
     * no report to write. After this, [begun] refuses new scenarios. [closing] is never cleared: it
     * lasts for the life of the process, so an app run has one report and no later one.
     */
    fun startClosing(): Boolean =
        synchronized(lock) {
            if (closing || !open) return false
            closing = true
            true
        }

    /** The report is written. The run stays closed. */
    fun written() {
        synchronized(lock) { open = false }
    }

    /**
     * Forget the run: nothing is open, closing or titled. Only [LsdContext.clear] calls it, for test
     * isolation. Not safe while the exit report is being written on another thread: that write's
     * [written] would then close the run that [LsdContext.clear] has just started.
     */
    fun reset() {
        synchronized(lock) {
            open = false
            closing = false
            reportTitle = null
            titles.clear()
        }
    }

    /** The title a new report gets: `lsd.mono.app.name`, else the application's main class, else "Application". */
    private fun computeTitle(): String = appName()?.trim()?.takeIf { it.isNotEmpty() } ?: mainClassName() ?: DEFAULT_TITLE

    private fun mainClassName(): String? {
        val first =
            mainCommand()
                ?.trim()
                ?.substringBefore(' ')
                ?.takeIf { it.isNotEmpty() } ?: return null
        // `java -jar app.jar` has the jar; `java -cp … com.acme.AppKt` the class.
        val name =
            if (first.endsWith(".jar", ignoreCase = true)) {
                first.substringAfterLast('/').substringAfterLast('\\').dropLast(".jar".length)
            } else {
                first.substringAfterLast('.').removeSuffix("Kt")
            }
        return name.takeIf { it.isNotEmpty() }
    }

    /** Says once that app mode is on, with where its scenarios go. */
    fun announce(
        title: String,
        url: String?,
    ) {
        if (!announced.compareAndSet(false, true)) return
        System
            .getLogger(LsdContext::class.java.name)
            .log(
                INFO,
                "LSD: app mode is on (lsd.mono.app.mode): the requests of '$title' are streamed to LSD Studio at $url, " +
                    "and the report is written when the application exits. For local development only: leave it off in production.",
            )
    }

    /** The title [scenario] began with, so the exit can complete it under that name. */
    fun titleOf(scenario: LsdScenario): String? = titles[scenario]

    /** What stands in the report for the [dropped] scenarios it no longer keeps. */
    fun droppedNote(
        dropped: Int,
        kept: Int,
        background: Int = 0,
    ): Scenario {
        val others = dropped - background
        val title =
            when {
                background == 0 -> "${scenarios(others, "earlier scenario")} not kept"
                others == 0 -> "${scenarios(background, "earlier background scenario")} not kept"
                else -> "${scenarios(others, "earlier scenario")} and ${scenarios(background, "background scenario")} not kept"
            }
        return Scenario(
            title = title,
            description =
                "The run handled more scenarios than a report keeps, so this one has only the last $kept. " +
                    "LSD Studio showed every scenario as it happened.",
            status = Status.WARN,
        )
    }

    private fun scenarios(
        count: Int,
        noun: String,
    ) = "$count $noun${if (count == 1) "" else "s"}"

    companion object {
        /** The report key of an app run's one report. */
        const val REPORT_KEY = "lsd-app-mode"

        /** How many scenarios the report keeps; the oldest are dropped from the file first. */
        const val DEFAULT_MAX_SCENARIOS = 500

        private const val DEFAULT_TITLE = "Application"
    }
}
