package io.github.lsdconsulting.lsd.mono.jvm.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ScenarioErrorTest {
    private val cause = IllegalStateException("boom")

    @Test
    fun `a shown stack is the cause's stack trace`() {
        val error = ScenarioError.of("Failed", cause, hideStacktrace = false)
        assertEquals("Failed", error.headline)
        assertEquals("boom", error.message)
        assertEquals(cause.stackTraceToString(), error.stack)
    }

    @Test
    fun `a hidden stack is replaced by the note, and the headline and message stay`() {
        assertEquals(
            ScenarioError("Failed", "boom", ScenarioError.HIDDEN_STACK),
            ScenarioError.of("Failed", cause, hideStacktrace = true),
        )
    }

    @Test
    fun `toString names the fields and leaves out a null stack`() {
        assertEquals(
            "ScenarioError(headline=Failed, message=boom, stack=trace)",
            ScenarioError("Failed", "boom", "trace").toString(),
        )
        assertEquals("ScenarioError(headline=Failed, message=boom)", ScenarioError("Failed", "boom", null).toString())
    }

    @Test
    fun `no cause means an empty message and the note, whether or not stacks are hidden`() {
        val expected = ScenarioError("Aborted", "", ScenarioError.HIDDEN_STACK)
        assertEquals(expected, ScenarioError.of("Aborted", null, hideStacktrace = false))
        assertEquals(expected, ScenarioError.of("Aborted", null, hideStacktrace = true))
    }
}
