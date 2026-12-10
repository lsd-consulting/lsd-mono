package io.github.lsdconsulting.lsd.mono.springboot.appmode

import io.github.lsdconsulting.lsd.mono.jvm.ExperimentalLsdStudioApi
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.springboot.LsdWebFilter
import io.github.lsdconsulting.lsd.mono.springboot.ParticipantNames
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.http.HttpMethod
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
}
