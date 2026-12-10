package io.github.lsdconsulting.lsd.mono.springboot.appmode

import io.github.lsdconsulting.lsd.mono.jvm.ExperimentalLsdStudioApi
import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.testing.ReportJson
import io.github.lsdconsulting.lsd.mono.jvm.testing.finishAppRun
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios
import org.junit.jupiter.api.Assertions.assertEquals
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.name

/** What each app mode test needs around its app: a fake Studio, the app mode properties, and the exit report. */
@OptIn(ExperimentalLsdStudioApi::class)
class AppModeRun(
    private val out: Path,
) : AutoCloseable {
    val lsd: LsdContext = LsdContext.instance
    val studio = FakeStudio()

    private val properties = listOf(LsdProperties.OUTPUT_DIR, LsdProperties.STUDIO_URL, LsdProperties.APP_MODE, LsdProperties.APP_NAME)
    private val before = properties.associateWith { System.getProperty(it) }

    init {
        lsd.clear()
    }

    fun on(mode: Boolean = true) {
        System.setProperty(LsdProperties.OUTPUT_DIR, out.toString())
        System.setProperty(LsdProperties.STUDIO_URL, studio.url)
        System.setProperty(LsdProperties.APP_MODE, mode.toString())
        System.setProperty(LsdProperties.APP_NAME, "Shop app")
    }

    /** Ends the run as the exit hook would, and reads the one report it wrote. */
    fun finish(): ReportJson {
        awaitSettled()
        finishAppRun(lsd)
        val files = Files.list(out).use { all -> all.filter { it.name.endsWith("-report.json") }.toList() }
        assertEquals(1, files.size, "one app report in ${Files.list(out).use { it.map(Path::name).toList() }}")
        return ReportJson.read(files.single())
    }

    /**
     * Waits until every request scenario has ended, and Studio has heard it. A client can have its reply before the
     * server's filter has unwound and drawn it, so a test that has its replies is not yet at the end.
     */
    fun awaitSettled() {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (SpringScenarios.appsInFlight() > 0 || studio.of("scenario.start").size != studio.of("scenario.end").size) {
            check(System.nanoTime() < until) { "scenarios that never ended: ${SpringScenarios.appsInFlight()} ${studio.types()}" }
            Thread.sleep(10)
        }
    }

    /** True when the run wrote no report at all. */
    fun wroteNothing(): Boolean {
        finishAppRun(lsd)
        return Files.list(out).use { files -> files.noneMatch { it.name.endsWith(".json") } }
    }

    /** Waits until Studio has received a frame of [type] more than [count] times. */
    fun awaitFrames(
        type: String,
        count: Int,
    ) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (studio.of(type).size < count) {
            check(System.nanoTime() < until) { "fewer than $count $type frames from the app: ${studio.types()}" }
            Thread.sleep(10)
        }
    }

    override fun close() {
        studio.close()
        lsd.clear()
        before.forEach { (name, value) -> if (value == null) System.clearProperty(name) else System.setProperty(name, value) }
    }
}

/** A point a request waits at inside its handler, so the test decides when it is in flight. */
class Gate {
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)

    /** Called by the handler: says it is here, then waits to be let go. */
    fun pass() {
        entered.countDown()
        check(release.await(20, TimeUnit.SECONDS)) { "the test never released the request" }
    }

    fun awaitEntered() = check(entered.await(20, TimeUnit.SECONDS)) { "the request never reached its handler" }

    fun release() = release.countDown()
}

/** The gates the handlers of the test apps wait at, by name; a name not asked for passes at once. */
object Gates {
    private val gates = java.util.concurrent.ConcurrentHashMap<String, Gate>()

    fun of(name: String): Gate = gates.computeIfAbsent(name) { Gate() }

    fun reset() = gates.clear()
}
