package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.domain.ScenarioError
import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.jvm.testing.ReportJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path

/** How an app-mode request ends is one policy, whichever server drew it (#225). */
@OptIn(InternalLsdApi::class)
@LsdTestConfig
class AppScenariosTest {
    @TempDir
    lateinit var tempDir: Path

    private class Wrapper(
        message: String,
        var inner: Throwable? = null,
    ) : RuntimeException(message) {
        override val cause: Throwable? get() = inner
    }

    private class Gone(
        message: String,
        cause: Throwable? = null,
    ) : RuntimeException(message, cause)

    private class SubWrapper(
        message: String,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    private val isWrapper = { e: Throwable -> e is Wrapper }
    private val isGone = { e: Throwable -> e is Gone }

    private fun selfCaused(): Throwable =
        object : RuntimeException("loop") {
            override val cause: Throwable get() = this
        }

    private fun verdict(
        failure: Throwable? = null,
        status: Int? = null,
        cancelled: Boolean = false,
        closedEarly: Boolean = false,
        wentAway: (Throwable) -> Boolean = { false },
        unwrap: (Throwable) -> Boolean = { false },
        label: (Int) -> String = Int::toString,
    ) = AppScenarios.verdict(RequestOutcome(failure, status, cancelled, closedEarly), wentAway, unwrap, label)

    private fun assertWarn(
        verdict: AppScenarios.Verdict,
        description: String,
    ) {
        assertEquals(Status.WARN, verdict.status)
        assertEquals(description, verdict.description)
        assertNull(verdict.error)
    }

    private fun assertError(
        verdict: AppScenarios.Verdict,
        error: ScenarioError,
    ) {
        assertEquals(Status.ERROR, verdict.status)
        assertNull(verdict.description)
        assertEquals(error, verdict.error)
    }

    // The reply, or the lack of one

    @Test
    fun `a request that replied is a success, with no description and no error`() {
        val verdict = verdict(status = 200)
        assertEquals(Status.SUCCESS, verdict.status)
        assertNull(verdict.description)
        assertNull(verdict.error)
    }

    @Test
    fun `a request with neither a reply nor a failure is a success`() {
        assertEquals(Status.SUCCESS, verdict().status)
    }

    @Test
    fun `a 4xx is the app's reply, not an error`() {
        assertEquals(Status.SUCCESS, verdict(status = 404).status)
        assertEquals(Status.SUCCESS, verdict(status = 499).status)
    }

    @Test
    fun `a 5xx is a server error naming the status as the adapter labels it`() {
        assertError(
            verdict(status = 500, label = { "$it Internal Server Error" }),
            ScenarioError.of("Server error", "The app replied 500 Internal Server Error", null),
        )
        assertError(verdict(status = 599), ScenarioError.of("Server error", "The app replied 599", null))
        assertEquals(500, AppScenarios.SERVER_ERROR)
    }

    // Failures

    @Test
    fun `a failure leaves its stack out when stack traces are hidden`() {
        val failure = IllegalStateException("boom")
        System.setProperty(LsdProperties.HIDE_STACKTRACE, "true")
        try {
            assertError(verdict(failure = failure), ScenarioError("IllegalStateException", "boom", ScenarioError.HIDDEN_STACK))
        } finally {
            System.clearProperty(LsdProperties.HIDE_STACKTRACE)
        }
    }

    @Test
    fun `a failure is an error named for its class, whatever the status was`() {
        val failure = IllegalStateException("boom")
        assertError(verdict(failure = failure), ScenarioError.of("IllegalStateException", failure, false))
        assertError(verdict(failure = failure, status = 200), ScenarioError.of("IllegalStateException", failure, false))
        assertError(verdict(failure = failure, status = 503), ScenarioError.of("IllegalStateException", failure, false))
    }

    @Test
    fun `a failure names the exception inside its wrappers`() {
        val root = IllegalStateException("boom")
        val wrapped = Wrapper("Request processing failed", Wrapper("again", root))
        assertError(verdict(failure = wrapped, unwrap = isWrapper), ScenarioError.of("IllegalStateException", root, false))
    }

    @Test
    fun `with no wrapper known a failure is named as it is`() {
        val wrapped = Wrapper("Request processing failed", IllegalStateException("boom"))
        assertError(verdict(failure = wrapped), ScenarioError.of("Wrapper", wrapped, false))
    }

    @Test
    fun `unwrapping stops at the first exception that is not a wrapper`() {
        val inner = IllegalArgumentException("inner", IllegalStateException("root"))
        val wrapped = Wrapper("outer", inner)
        assertError(verdict(failure = wrapped, unwrap = isWrapper), ScenarioError.of("IllegalArgumentException", inner, false))
    }

    @Test
    fun `a wrapper with no cause is the error itself`() {
        val lone = Wrapper("nothing inside")
        assertError(verdict(failure = lone, unwrap = isWrapper), ScenarioError.of("Wrapper", lone, false))
    }

    @Test
    fun `a wrapper that is its own cause is the error itself`() {
        val loop = selfCaused()
        assertError(verdict(failure = loop, unwrap = { true }), ScenarioError.of(loop.javaClass.simpleName, loop, false))
    }

    @Test
    fun `wrappers that cause each other stop at the bound rather than looping`() {
        val a = Wrapper("a")
        val b = Wrapper("b", a)
        a.inner = b
        val verdict = verdict(failure = a, unwrap = isWrapper)
        assertEquals(Status.ERROR, verdict.status)
        assertEquals("Wrapper", verdict.error?.headline)
    }

    @Test
    fun `unwrapping goes at most eight levels deep`() {
        val root = IllegalStateException("root")
        val levels = mutableListOf<Throwable>(root)
        repeat(10) { levels += Wrapper("level $it", levels.last()) }
        // levels[10] is the outermost; eight unwraps reach levels[2].
        assertError(verdict(failure = levels[10], unwrap = isWrapper), ScenarioError.of("Wrapper", levels[2], false))
    }

    @Test
    fun `a wrapper exactly eight levels over the cause is unwrapped to it`() {
        val root = IllegalStateException("root")
        var failure: Throwable = root
        repeat(8) { failure = Wrapper("level $it", failure) }
        assertError(verdict(failure = failure, unwrap = isWrapper), ScenarioError.of("IllegalStateException", root, false))
    }

    // The caller went away

    @Test
    fun `a cancelled request is the caller going away, whatever else is known`() {
        assertWarn(verdict(cancelled = true), AppScenarios.WENT_AWAY)
        assertWarn(verdict(cancelled = true, status = 200), AppScenarios.WENT_AWAY)
        assertWarn(verdict(cancelled = true, status = 500), AppScenarios.WENT_AWAY)
        assertWarn(verdict(cancelled = true, failure = IllegalStateException("boom")), AppScenarios.WENT_AWAY)
        assertWarn(verdict(cancelled = true, closedEarly = true), AppScenarios.WENT_AWAY)
    }

    @Test
    fun `a failure the adapter says is the caller going is a warning, not an error`() {
        assertWarn(verdict(failure = Gone("gone"), wentAway = isGone), AppScenarios.WENT_AWAY)
        assertWarn(verdict(failure = Gone("gone"), status = 500, wentAway = isGone), AppScenarios.WENT_AWAY)
    }

    @Test
    fun `the same failure is an error when the adapter does not know it as the caller going`() {
        val failure = Gone("gone")
        assertError(verdict(failure = failure), ScenarioError.of("Gone", failure, false))
    }

    @Test
    fun `a cause of the failure, up to eight deep, can be the caller going`() {
        var failure: Throwable = Gone("deep")
        repeat(7) { failure = RuntimeException("level $it", failure) }
        assertWarn(verdict(failure = failure, wentAway = isGone), AppScenarios.WENT_AWAY)
    }

    @Test
    fun `a cause more than eight deep is not looked for`() {
        var failure: Throwable = Gone("too deep")
        repeat(8) { failure = RuntimeException("level $it", failure) }
        assertEquals(Status.ERROR, verdict(failure = failure, wentAway = isGone).status)
    }

    @Test
    fun `a cause chain that loops is walked eight times and stops`() {
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertEquals(Status.ERROR, verdict(failure = a, wentAway = isGone).status)
        val seen = mutableListOf<String?>()
        verdict(failure = a, wentAway = {
            seen += it.message
            false
        })
        assertEquals(listOf("a", "b", "a", "b", "a", "b", "a", "b"), seen)
    }

    @Test
    fun `the walk looks at the failure first, then each cause in turn`() {
        val seen = mutableListOf<String?>()
        verdict(failure = RuntimeException("one", RuntimeException("two", RuntimeException("three"))), wentAway = {
            seen += it.message
            false
        })
        assertEquals(listOf("one", "two", "three"), seen)
    }

    @Test
    fun `an exception that is its own cause is looked at, at most eight times, and the walk stops`() {
        var looked = 0
        val verdict =
            verdict(failure = selfCaused(), wentAway = {
                looked++
                false
            })
        assertEquals(AppScenarios.MAX_CAUSES, looked)
        assertEquals(Status.ERROR, verdict.status)
    }

    @Test
    fun `a broken pipe, a reset or a closed connection is the caller going, with no help from the adapter`() {
        listOf("Broken pipe", "Connection reset by peer", "Connection closed", "java.io.IOException: Broken pipe (Write failed)").forEach { message ->
            assertWarn(verdict(failure = IOException(message)), AppScenarios.WENT_AWAY)
        }
        assertWarn(verdict(failure = RuntimeException("wrapped", IOException("Broken pipe"))), AppScenarios.WENT_AWAY)
    }

    @Test
    fun `an IO failure for any other reason is an error`() {
        val failure = IOException("disk full")
        assertError(verdict(failure = failure), ScenarioError.of("IOException", failure, false))
    }

    @Test
    fun `those words in an exception that is not an IO one are not the caller going`() {
        val failure = IllegalStateException("Broken pipe")
        assertError(verdict(failure = failure), ScenarioError.of("IllegalStateException", failure, false))
    }

    @Test
    fun `the caller going wins over unwrapping`() {
        val wrapped = Wrapper("Request processing failed", Gone("gone"))
        assertWarn(verdict(failure = wrapped, wentAway = isGone, unwrap = isWrapper), AppScenarios.WENT_AWAY)
    }

    // A reply cut short

    @Test
    fun `a reply cut short is a warning when it was otherwise fine`() {
        assertWarn(verdict(status = 200, closedEarly = true), AppScenarios.CUT_SHORT)
        assertWarn(verdict(closedEarly = true), AppScenarios.CUT_SHORT)
    }

    @Test
    fun `a failure or a server error outranks a reply cut short`() {
        val failure = IllegalStateException("boom")
        assertError(verdict(failure = failure, closedEarly = true), ScenarioError.of("IllegalStateException", failure, false))
        assertError(verdict(status = 500, closedEarly = true), ScenarioError.of("Server error", "The app replied 500", null))
    }

    @Test
    fun `a reply that was not cut short is not a warning`() {
        assertFalse(verdict(status = 200, closedEarly = false).status == Status.WARN)
    }

    // Titles and adapter helpers

    @Test
    fun `a title is the method and the path, kept to 200 characters`() {
        assertEquals("GET /orders/42", AppScenarios.title("GET", "/orders/42"))
        assertEquals("GET /", AppScenarios.title("GET", ""))
        val long = AppScenarios.title("POST", "/" + "x".repeat(500))
        assertEquals(200, AppScenarios.MAX_TITLE)
        assertEquals(AppScenarios.MAX_TITLE, long.length)
        assertTrue(long.startsWith("POST /xxx"))
        // 200 characters exactly are kept whole; one more is cut.
        assertEquals("GET /" + "y".repeat(195), AppScenarios.title("GET", "/" + "y".repeat(195)))
        assertEquals("GET /" + "y".repeat(195), AppScenarios.title("GET", "/" + "y".repeat(196)))
    }

    @Test
    fun `the causes of an exception are bounded at eight`() {
        assertEquals(8, AppScenarios.MAX_CAUSES)
        var failure: Throwable = RuntimeException("0")
        repeat(20) { failure = RuntimeException("$it", failure) }
        assertEquals(8, AppScenarios.causes(failure).count())
    }

    @Test
    fun `named matches the exact class by name, not its subclasses`() {
        val matches = AppScenarios.named(setOf(IOException::class.java.name))
        assertTrue(matches(IOException("x")))
        assertFalse(matches(java.io.FileNotFoundException("x")))
        assertFalse(matches(RuntimeException("x")))
        assertFalse(AppScenarios.named(emptySet())(IOException("x")))
    }

    @Test
    fun `extending matches the class or any of its superclasses by name`() {
        val matches = AppScenarios.extending(setOf(Exception::class.java.name))
        assertTrue(matches(Exception("x")))
        assertTrue(matches(SubWrapper("x")))
        assertTrue(matches(IOException("x")))
        assertFalse(matches(Error("x")))
        assertFalse(AppScenarios.extending(emptySet())(Exception("x")))
    }

    // Completing a real scenario

    private class Completed(
        val title: String,
        val status: String?,
        val description: String?,
        val headline: String?,
        val message: String?,
    ) {
        fun fields() = listOf(title, status, description, headline, message)
    }

    private fun assertCompleted(
        expected: List<String?>,
        done: Completed,
    ) = assertEquals(expected, done.fields())

    private fun completed(
        title: String,
        outcome: RequestOutcome,
        wentAway: (Throwable) -> Boolean = { false },
        unwrap: (Throwable) -> Boolean = { false },
        statusLabel: (Int) -> String = Int::toString,
    ): Completed {
        val lsd = LsdContext()
        val scenario = lsd.beginScenario(reportKey = "app", bindCurrentThread = false)
        AppScenarios.complete(scenario, title, outcome, wentAway, unwrap, statusLabel)
        val found = ReportJson.read(lsd.completeReport("App", "app").reportJson).scenario(title)
        return Completed(found.title, found.status, found.description, found.error?.string("headline"), found.error?.string("message"))
    }

    @Test
    fun `completing a scenario writes the title and a success`() {
        assertCompleted(listOf("GET /orders", "success", null, null, null), completed("GET /orders", RequestOutcome(null, 200)))
    }

    @Test
    fun `completing a scenario for a cancelled request writes the warning`() {
        assertCompleted(
            listOf("GET /slow", "warn", AppScenarios.WENT_AWAY, null, null),
            completed("GET /slow", RequestOutcome(null, null, cancelled = true)),
        )
    }

    @Test
    fun `completing a scenario for a cut reply writes the warning`() {
        assertCompleted(
            listOf("GET /stream", "warn", AppScenarios.CUT_SHORT, null, null),
            completed("GET /stream", RequestOutcome(null, 200, closedEarly = true)),
        )
    }

    @Test
    fun `completing a scenario for a server error writes the error with the adapter's label`() {
        assertCompleted(
            listOf("GET /broken", "error", null, "Server error", "The app replied 503 Service Unavailable"),
            completed("GET /broken", RequestOutcome(null, 503), statusLabel = { "$it Service Unavailable" }),
        )
    }

    @Test
    fun `completing a scenario for a failure writes the error for the exception inside the wrapper`() {
        val wrapped = Wrapper("Request processing failed", IllegalStateException("boom"))
        val done = completed("GET /fails", RequestOutcome(wrapped, 500), unwrap = isWrapper)
        assertCompleted(listOf("GET /fails", "error", null, "IllegalStateException", "boom"), done)
    }

    @Test
    fun `completing a scenario for a failure the adapter knows as the caller going writes the warning`() {
        assertCompleted(
            listOf("GET /gone", "warn", AppScenarios.WENT_AWAY, null, null),
            completed("GET /gone", RequestOutcome(Gone("gone"), null), wentAway = isGone),
        )
    }

    @Test
    fun `the default adapter hooks know nothing of any framework`() {
        assertEquals("error", completed("GET /a", RequestOutcome(Gone("gone"), null)).status)
        assertEquals("Server error", completed("GET /b", RequestOutcome(null, 500)).headline)
        assertEquals("The app replied 500", completed("GET /c", RequestOutcome(null, 500)).message)
    }
}
