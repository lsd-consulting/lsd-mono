package io.github.lsdconsulting.lsd.mono.springboot.appmode

import io.github.lsdconsulting.lsd.mono.jvm.ExperimentalLsdStudioApi
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.springboot.AppRequest
import io.github.lsdconsulting.lsd.mono.springboot.LsdWebFilter
import io.github.lsdconsulting.lsd.mono.springboot.ParticipantNames
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.mock.env.MockEnvironment
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.web.server.MockServerWebExchange
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.nio.file.Path

/** The WebFlux filter's body-read paths in app mode, which a real socket reaches only as an error: here the exchange is cancelled. */
@OptIn(ExperimentalLsdStudioApi::class)
@LsdTestConfig(deterministicIds = true)
class AppModeWebFilterTest {
    @TempDir
    lateinit var out: Path

    private lateinit var run: AppModeRun

    @BeforeEach
    fun start() {
        run = AppModeRun(out)
        run.on()
    }

    @AfterEach
    fun stop() = run.close()

    private fun post(body: Flux<org.springframework.core.io.buffer.DataBuffer>): MockServerWebExchange =
        MockServerWebExchange.from(
            MockServerHttpRequest
                .method(HttpMethod.POST, "/echo")
                .header("Content-Length", "10")
                .header("Content-Type", "text/plain")
                .body(body),
        )

    @Test
    fun `an exchange cancelled while its body is being read ends the scenario as a warning`() {
        val filter = LsdWebFilter(ParticipantNames(MockEnvironment().withProperty("spring.application.name", "shop")))
        val chain = WebFilterChain { Mono.empty() }
        val subscription = filter.filter(post(Flux.never()), chain).subscribe()
        assertEquals(1, SpringScenarios.appsInFlight(), "the request began on subscription")
        subscription.dispose()

        val report = run.finish()
        assertEquals(0, SpringScenarios.appsInFlight())
        assertEquals("warn", report.scenario("POST /echo").status, report.text)
    }

    /**
     * A reply whose status is [status], written as a stream the client stops taking after its first part: the
     * server stops writing it (bodyCut) and still ends the exchange as if all was well.
     */
    private fun cutReply(status: HttpStatus) {
        val filter = LsdWebFilter(ParticipantNames(MockEnvironment().withProperty("spring.application.name", "shop")))
        val exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/cut"))
        exchange.response.setWriteHandler { body -> body.take(1).then() }
        val chain =
            WebFilterChain { served ->
                served.response.statusCode = status
                val buffers = served.response.bufferFactory()
                served.response.writeWith(Flux.just(buffers.wrap("one".toByteArray()), buffers.wrap("two".toByteArray())))
            }
        filter.filter(exchange, chain).block()
    }

    @Test
    fun `a reply cut short after a 5xx is drawn as an error`() {
        cutReply(HttpStatus.INTERNAL_SERVER_ERROR)

        val report = run.finish()
        assertEquals(0, SpringScenarios.appsInFlight())
        val drawn = report.scenario("GET /cut")
        assertEquals("error", drawn.status, drawn.json)
        assertEquals("Server error", drawn.error?.string("headline"), drawn.json)
    }

    @Test
    fun `a reply cut short that was otherwise fine is drawn as a warning that says it was cut short`() {
        cutReply(HttpStatus.OK)

        val report = run.finish()
        assertEquals(0, SpringScenarios.appsInFlight())
        val drawn = report.scenario("GET /cut")
        assertEquals("warn", drawn.status, drawn.json)
        assertEquals("The reply was cut short before its end.", drawn.description, drawn.json)
    }

    @Test
    fun `a body that cannot be read ends the scenario as an error`() {
        val filter = LsdWebFilter(ParticipantNames(MockEnvironment().withProperty("spring.application.name", "shop")))
        val chain = WebFilterChain { Mono.empty() }
        filter.filter(post(Flux.error(IllegalStateException("body gone"))), chain).onErrorResume { Mono.empty() }.block()

        val report = run.finish()
        assertEquals(0, SpringScenarios.appsInFlight())
        assertEquals("error", report.scenario("POST /echo").status, report.text)
        assertEquals("IllegalStateException", report.scenario("POST /echo").error?.string("headline"), report.text)
    }

    /** Two ServletExceptions whose causes are each other. */
    private class Loop : jakarta.servlet.ServletException() {
        var next: Throwable? = null

        override val cause: Throwable?
            get() = next
    }

    private fun cyclicWrappers(): Throwable {
        val a = Loop()
        val b = Loop()
        a.next = b
        b.next = a
        return a
    }

    @Test
    fun `a wrapper chain that loops ends the scenario, naming a wrapper`() {
        val app = checkNotNull(AppRequest.begin("GET", "/loop"))
        val thread = Thread { app.end(cyclicWrappers(), 500) }
        thread.isDaemon = true
        thread.start()
        thread.join(5_000)
        assertTrue(!thread.isAlive, "end() returned: the loop over the causes is bounded")

        val report = run.finish()
        val drawn = report.scenario("GET /loop")
        assertEquals("error", drawn.status, drawn.json)
        assertEquals("Loop", drawn.error?.string("headline"), drawn.json)
    }

    @Test
    fun `a very long path is kept short in the title`() {
        val path = "/" + "a".repeat(300)
        checkNotNull(AppRequest.begin("GET", path)).end(null, 200)

        val report = run.finish()
        val title = report.titles.single()
        assertEquals(200, title.length, title)
        assertEquals(("GET " + path).take(200), title)
    }
}
