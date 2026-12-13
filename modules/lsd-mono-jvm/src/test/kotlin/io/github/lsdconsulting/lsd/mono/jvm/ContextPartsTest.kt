package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Participant
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

/** The small parts [LsdContext] is split into (R3): its guard, listeners, participants and scenario factory. */
@LsdTestConfig
class ContextPartsTest {
    @TempDir
    lateinit var tempDir: Path

    private val records = ArrayList<LogRecord>()
    private val handler =
        object : Handler() {
            override fun publish(record: LogRecord) {
                synchronized(records) { records += record }
            }

            override fun flush() = Unit

            override fun close() = Unit
        }
    private val logger = Logger.getLogger(LsdContext::class.java.name)

    @BeforeEach
    fun listen() {
        logger.addHandler(handler)
    }

    @AfterEach
    fun stopListening() {
        logger.removeHandler(handler)
    }

    private fun logged(text: String): List<Level> = synchronized(records) { records.filter { it.message.contains(text) }.map { it.level } }

    @Test
    fun `the guard returns the fallback, and warns once for each kind of failure`() {
        val guard = CaptureGuard()
        repeat(2) { assertEquals("fallback", guard.guarded("kind-a", { "fallback" }) { error("boom") }) }
        assertEquals("fallback", guard.guarded("kind-b", { "fallback" }) { error("boom") })
        assertEquals("fine", guard.guarded("kind-a", { "fallback" }) { "fine" })
        // The second failure of a kind goes at DEBUG, below what the logger passes on.
        assertEquals(listOf(Level.WARNING), logged("(kind-a)"))
        assertEquals(listOf(Level.WARNING), logged("(kind-b)"))
    }

    @Test
    fun `the guard lets a virtual machine error through`() {
        assertThrows<StackOverflowError> { CaptureGuard().guarded("kind", { Unit }) { throw StackOverflowError() } }
    }

    @Test
    fun `listeners are those given at the time, and one that throws does not stop the next`() {
        val heard = ArrayList<String>()
        val given =
            mutableListOf<ScenarioListener>(
                object : ScenarioListener {
                    override fun begun(reportKey: String?): Unit = error("listener down")
                },
                ContextParts.Notes(heard),
            )
        val listeners = ScenarioListeners(given, CaptureGuard())
        given +=
            object : ScenarioListener {
                override fun begun(reportKey: String?) {
                    heard += "late"
                }

                override val exitHookRegistered: Boolean get() = true
            }
        listeners.broadcast { it.begun("r") }
        assertEquals(listOf("begun r"), heard)
        assertFalse(listeners.exitHookRegistered, "the listener added later is not one of them")
        assertEquals(listOf(Level.WARNING), logged("listener down"))
        val hooked = ScenarioListeners(listOf(object : ScenarioListener {}, given.last()), CaptureGuard())
        assertTrue(hooked.exitHookRegistered)
    }

    @Test
    fun `participants declared outside a scenario are shared, and a scenario's own hide them`() {
        val parts = ContextParts(tempDir)
        val default = parts.scenarios.defaultScenario
        parts.participants.declare(default, listOf(Participant(name = "Web Shop", id = "shop")))
        val running = parts.scenarios.begin("r", "one", bindCurrentThread = false)
        assertEquals("shop", parts.participants.resolve(running, "Web Shop").id, "a scenario sees the shared one")
        parts.participants.declare(running, listOf(Participant(name = "Shop", id = "shop")))
        assertEquals("Shop", parts.participants.resolve(running, "shop").name, "its own declaration wins")
        assertEquals("Web Shop", parts.participants.resolve(default, "shop").name, "the shared one is unchanged")

        parts.participants.clear()
        val other = parts.scenarios.begin("r", "two", bindCurrentThread = false)
        assertNotEquals("Web Shop", parts.participants.resolve(other, "shop").name, "clear forgets the shared ones")
    }

    @Test
    fun `the registry makes its scenarios with the factory, background flag included`() {
        val parts = ContextParts(tempDir)
        assertFalse(parts.scenarios.defaultScenario.background)
        val background = parts.scenarios.begin(AppMode.REPORT_KEY, "bg", bindCurrentThread = false, background = true)
        val plain = parts.scenarios.begin(AppMode.REPORT_KEY, "req", bindCurrentThread = false)
        assertTrue(background.background)
        assertFalse(plain.background)
        assertTrue(parts.run.idle.owns(background))
        assertFalse(parts.run.idle.owns(plain))
    }

    @Test
    fun `a scenario whose key looks like a background one is not taken for one`() {
        val context = LsdContext(emptyList(), ContextParts.NotesSink(tempDir))
        val lookalike = context.beginScenario(key = IdleCaptures.KEY_PREFIX + "mine", bindCurrentThread = false)
        assertFalse(context.idle.owns(lookalike))
        lookalike.addFact("k", "v")
        lookalike.complete("Mine")
        assertFalse(lookalike.isActive)
    }
}
