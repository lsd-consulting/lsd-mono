package io.github.lsdconsulting.lsd.mono.springboot

import io.github.lsdconsulting.lsd.mono.jvm.ExperimentalLsdStudioApi
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.springboot.appmode.AppModeRun
import jakarta.servlet.DispatcherType
import jakarta.servlet.FilterChain
import jakarta.servlet.RequestDispatcher
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.mock.env.MockEnvironment
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.io.IOException
import java.nio.file.Path

@OptIn(ExperimentalLsdStudioApi::class)
@LsdTestConfig(deterministicIds = true)
class LsdInboundFilterTest {
    @TempDir
    lateinit var out: Path

    private lateinit var run: AppModeRun
    private val inbound = LsdInboundFilter(ParticipantNames(MockEnvironment().withProperty("spring.application.name", "shop")))
    private val request =
        MockHttpServletRequest("GET", "/forever").apply {
            setDispatcherType(DispatcherType.INCLUDE)
        }
    private val response = MockHttpServletResponse()

    @BeforeEach
    fun start() {
        run = AppModeRun(out)
        run.on()
    }

    @AfterEach
    fun stop() = run.close()

    @Test
    fun `an error-page include passes through the original request and response and starts no scenario`() {
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, IOException("Broken pipe"))
        response.flushBuffer()
        var calls = 0
        val chain =
            FilterChain { served, answered ->
                calls++
                assertSame(request, served)
                assertSame(response, answered)
                assertEquals(0, SpringScenarios.appsInFlight())
                assertNull(SpringScenarios.resolve())
            }

        inbound.doFilter(request, response, chain)

        assertEquals(1, calls)
        assertEquals(0, SpringScenarios.appsInFlight())
        assertTrue(run.wroteNothing(), "no report is written")
        assertEquals(emptyList<String>(), run.studio.types())
    }

    @Test
    fun `an include without an error is drawn as a request`() {
        var calls = 0
        val chain =
            FilterChain { served, answered ->
                calls++
                assertEquals("/forever", (served as HttpServletRequest).requestURI)
                assertInstanceOf(TeeResponse::class.java, answered)
                assertEquals(1, SpringScenarios.appsInFlight())
            }

        inbound.doFilter(request, response, chain)

        assertEquals(1, calls)
        assertEquals(0, SpringScenarios.appsInFlight())
        val report = run.finish()
        assertEquals(listOf("GET /forever"), report.titles, report.text)
    }
}
