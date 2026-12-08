package io.github.lsdconsulting.lsd.mono.jvm.live

import io.github.lsdconsulting.lsd.mono.jvm.ExperimentalLsdStudioApi
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.report.model.testing.Json
import io.github.lsdconsulting.lsd.mono.report.model.testing.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * An application in app mode that is stopped (SIGTERM, which runs shutdown hooks) has its report
 * written and finished with LSD Studio (#225). These tests fork a JVM, as [LiveExitTest] does.
 */
@OptIn(ExperimentalLsdStudioApi::class)
@LsdTestConfig
class AppModeExitTest {
    @TempDir
    lateinit var tempDir: Path

    private fun types(frames: List<String>): List<String?> = frames.map { (Json.parse(it) as JsonObject).string("type") }

    private fun fork(
        studioUrl: String,
        appMode: Boolean,
    ): Pair<Process, CopyOnWriteArrayList<String>> {
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val command =
            buildList {
                add(java)
                add("-cp")
                add(System.getProperty("java.class.path"))
                add("-D${LsdProperties.OUTPUT_DIR}=$tempDir")
                add("-D${LsdProperties.STUDIO_URL}=$studioUrl")
                add("-D${LsdProperties.APP_NAME}=Orders app")
                if (appMode) add("-D${LsdProperties.APP_MODE}=true")
                add(AppForkedRun::class.java.name)
            }
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val lines = CopyOnWriteArrayList<String>()
        Thread { process.inputStream.bufferedReader().forEachLine(lines::add) }.apply {
            isDaemon = true
            start()
        }
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (LiveForkedRun.READY !in lines) {
            check(System.nanoTime() < until && process.isAlive) { "the forked JVM never said ready. Its output:\n${lines.joinToString("\n")}" }
            Thread.sleep(10)
        }
        return process to lines
    }

    private fun reportFiles(): List<Path> =
        Files.list(tempDir).use { files -> files.filter { it.extension == "json" && it.name != "index.json" }.toList() }

    @Test
    fun `a stopped app has its report written, its open request marked, and Studio told it is done`() {
        assumeFalse(System.getProperty("os.name").lowercase().contains("win"), "Process.destroy() is a hard kill on Windows")
        TestStudio().use { studio ->
            val (process, lines) = fork(studio.url, appMode = true)
            try {
                process.destroy() // SIGTERM
                assertTrue(process.waitFor(20, TimeUnit.SECONDS), "the app stopped. Its output:\n${lines.joinToString("\n")}")
                assertEquals(143, process.exitValue())
            } finally {
                process.destroyForcibly()
            }
            assertTrue(studio.awaitClosed(), "the stream is finished")
            val report = Json.parse(reportFiles().single().readText()) as JsonObject
            assertEquals("Orders app", report.string("title"))
            val scenarios = report.objects("scenarios")
            assertEquals(listOf("GET /orders", "POST /orders"), scenarios.map { it.string("title") })
            assertEquals(listOf("success", "warn"), scenarios.map { it.string("status") }, "the request in flight is not left looking finished")
            assertEquals(1, types(studio.frames).count { it == "report.done" })
            assertEquals(1, studio.replies.count { (Json.parse(it) as JsonObject).string("type") == "stored" })
            assertEquals(1, studio.connections.get())
            // The one line app mode says it is on, and nothing else, at startup or exit.
            assertEquals(1, lines.count { it.contains("app mode is on") }, lines.joinToString("\n"))
        }
    }

    @Test
    fun `a stopped app writes its report even when LSD Studio cannot be reached`() {
        assumeFalse(System.getProperty("os.name").lowercase().contains("win"), "Process.destroy() is a hard kill on Windows")
        // Port 1 refuses the connection at once, so live capture turns itself off and only app mode keeps the hook.
        val (process, lines) = fork("ws://127.0.0.1:1/ws/captures", appMode = true)
        try {
            Thread.sleep(2_000) // let the connect fail
            process.destroy() // SIGTERM
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "the app stopped. Its output:\n${lines.joinToString("\n")}")
            assertEquals(143, process.exitValue())
        } finally {
            process.destroyForcibly()
        }
        val report = Json.parse(reportFiles().single().readText()) as JsonObject
        assertEquals("Orders app", report.string("title"))
        val scenarios = report.objects("scenarios")
        assertEquals(listOf("GET /orders", "POST /orders"), scenarios.map { it.string("title") })
        assertEquals(listOf("success", "warn"), scenarios.map { it.string("status") })
    }

    @Test
    fun `an app without app mode captures nothing and writes nothing`() {
        assumeFalse(System.getProperty("os.name").lowercase().contains("win"), "Process.destroy() is a hard kill on Windows")
        TestStudio().use { studio ->
            val (process, lines) = fork(studio.url, appMode = false)
            try {
                process.destroy()
                assertTrue(process.waitFor(20, TimeUnit.SECONDS), lines.joinToString("\n"))
            } finally {
                process.destroyForcibly()
            }
            assertEquals(emptyList<Path>(), reportFiles())
            assertEquals(0, studio.connections.get())
            assertEquals(emptyList<String>(), lines.filter { it != LiveForkedRun.READY })
        }
    }
}
