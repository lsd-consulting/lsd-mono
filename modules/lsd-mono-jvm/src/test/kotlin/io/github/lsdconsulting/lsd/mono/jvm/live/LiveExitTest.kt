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
import java.net.ServerSocket
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * A run that ends with its report still open, killed partway, is stored by LSD Studio rather than
 * left cut off: the sender finishes it from a shutdown hook (#204). These tests fork a JVM and end
 * it with SIGTERM, which runs shutdown hooks. SIGKILL cannot be caught by anything.
 */
@OptIn(ExperimentalLsdStudioApi::class)
@LsdTestConfig
class LiveExitTest {
    @TempDir
    lateinit var tempDir: Path

    private fun types(frames: List<String>): List<String?> = frames.map { (Json.parse(it) as JsonObject).string("type") }

    private class Fork(
        val process: Process,
    ) {
        /** Every line the fork prints (its error output too), read as it comes so a full pipe never stops it. */
        private val lines = CopyOnWriteArrayList<String>()
        private val reader =
            Thread { process.inputStream.bufferedReader().forEachLine(lines::add) }.apply {
                isDaemon = true
                start()
            }

        fun awaitReady() {
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (LiveForkedRun.READY !in lines) {
                check(System.nanoTime() < until) { "the forked JVM never said ready. Its output:\n${lines.joinToString("\n")}" }
                if (!process.isAlive) {
                    reader.join(5_000) // what it printed last is in lines now
                    check(LiveForkedRun.READY in lines) {
                        "the forked JVM ended before saying ready (exit ${process.exitValue()}). Its output:\n${lines.joinToString("\n")}"
                    }
                    return
                }
                Thread.sleep(10)
            }
        }

        fun exitWithin(seconds: Long): Int {
            check(process.waitFor(seconds, TimeUnit.SECONDS)) { "the forked JVM did not exit within ${seconds}s. Its output:\n${lines.joinToString("\n")}" }
            return process.exitValue()
        }

        /** What the fork printed after it said ready, once it has exited. */
        fun outputAfterReady(): String {
            reader.join(5_000)
            return lines.drop(lines.indexOf(LiveForkedRun.READY) + 1).joinToString("\n")
        }
    }

    private fun fork(
        mode: String,
        studioUrl: String?,
    ): Fork {
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val command =
            buildList {
                add(java)
                add("-cp")
                add(System.getProperty("java.class.path"))
                add("-D${LsdProperties.OUTPUT_DIR}=$tempDir")
                if (studioUrl != null) add("-D${LsdProperties.STUDIO_URL}=$studioUrl")
                add(LiveForkedRun::class.java.name)
                add(mode)
            }
        return Fork(ProcessBuilder(command).redirectErrorStream(true).start())
    }

    private fun awaitFrames(
        studio: TestStudio,
        done: (List<String>) -> Boolean,
    ) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done(studio.frames.toList())) {
            check(System.nanoTime() < until) { "LSD Studio did not get the frames in time: ${types(studio.frames)}" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `a JVM killed mid-scenario has its report stored, with what was queued and no scenario end`() {
        assumeFalse(System.getProperty("os.name").lowercase().contains("win"), "Process.destroy() is a hard kill on Windows")
        TestStudio().use { studio ->
            val fork = fork("killed", studio.url)
            try {
                fork.awaitReady()
                // Slow runners: let the fork connect first, so the exit has only the rest to flush in its two seconds.
                awaitFrames(studio) { types(it).contains("hello") }
                val started = System.nanoTime()
                fork.process.destroy() // SIGTERM
                val exit = fork.exitWithin(20)
                val tookMs = Duration.ofNanos(System.nanoTime() - started).toMillis()
                assertEquals(143, exit, "ended by the signal, after its hooks ran")
                assertTrue(tookMs < 10_000, "the exit was not held up: ${tookMs}ms")
                assertEquals("", fork.outputAfterReady(), "nothing printed or warned at exit")
            } finally {
                fork.process.destroyForcibly()
            }
            awaitFrames(studio) { types(it).contains("report.done") }
            // LSD Studio stores a scenario with no end as still capturing; the kill left it open.
            assertEquals(listOf("hello", "scenario.start", "event", "event", "report.done"), types(studio.frames))
            assertEquals(1, studio.replies.count { (Json.parse(it) as JsonObject).string("type") == "stored" }, "LSD Studio stored it")
            assertEquals(1, studio.connections.get())
        }
    }

    @Test
    fun `a clean run still finishes its report once`() {
        TestStudio().use { studio ->
            val fork = fork("clean", studio.url)
            try {
                fork.awaitReady()
                assertEquals(0, fork.exitWithin(20))
            } finally {
                fork.process.destroyForcibly()
            }
            assertTrue(studio.awaitClosed())
            assertEquals(listOf("hello", "scenario.start", "event", "event", "scenario.end", "report.done"), types(studio.frames))
            assertEquals(1, studio.replies.count { (Json.parse(it) as JsonObject).string("type") == "stored" })
            assertEquals(1, studio.connections.get())
        }
    }

    @Test
    fun `a JVM killed with live capture off does not connect, and exits at once`() {
        assumeFalse(System.getProperty("os.name").lowercase().contains("win"), "Process.destroy() is a hard kill on Windows")
        TestStudio().use { studio ->
            val fork = fork("killed", studioUrl = null)
            try {
                fork.awaitReady()
                val started = System.nanoTime()
                fork.process.destroy()
                assertEquals(143, fork.exitWithin(20))
                assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(10), "exited at once")
                // The fork was never told about the Studio, so it is the fork's own output that shows it did nothing at exit.
                assertEquals("", fork.outputAfterReady(), "nothing printed or warned at exit")
            } finally {
                fork.process.destroyForcibly()
            }
            assertEquals(0, studio.connections.get())
        }
    }

    @Test
    fun `a JVM killed while LSD Studio is not running exits promptly`() {
        assumeFalse(System.getProperty("os.name").lowercase().contains("win"), "Process.destroy() is a hard kill on Windows")
        val port = ServerSocket(0).use { it.localPort }
        val fork = fork("killed", "ws://127.0.0.1:$port/ws/captures")
        try {
            fork.awaitReady()
            val started = System.nanoTime()
            fork.process.destroy()
            assertEquals(143, fork.exitWithin(20))
            assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(10), "exited promptly")
        } finally {
            fork.process.destroyForcibly()
        }
    }
}
