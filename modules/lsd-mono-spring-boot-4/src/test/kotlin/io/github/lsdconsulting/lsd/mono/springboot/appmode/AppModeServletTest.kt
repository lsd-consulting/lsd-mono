package io.github.lsdconsulting.lsd.mono.springboot.appmode

import io.github.lsdconsulting.lsd.mono.jvm.ExperimentalLsdStudioApi
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.boot.WebApplicationType
import org.springframework.context.ConfigurableApplicationContext
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** App mode (#225) in a Spring MVC app. */
@OptIn(ExperimentalLsdStudioApi::class)
@LsdTestConfig(deterministicIds = true)
class AppModeServletTest : AppModeContract() {
    override val appClass: Class<*> = ServletApp::class.java
    override val webType = WebApplicationType.SERVLET

    override fun background(app: ConfigurableApplicationContext) {
        app.getBean(ServletShop::class.java).background()
    }

    @Test
    fun `a request served on another thread is completed once its reply is written, not when the handler returns`() {
        run.on()
        val port = serve()
        val reply = get(port, "/later")
        Gates.of("later").awaitEntered()
        // The handler has returned and the request is still running.
        Thread.sleep(300)
        assertEquals(emptyList<String>(), run.studio.types().filter { it == "scenario.end" })
        Gates.of("later").release()
        assertEquals("later", reply.get(25, TimeUnit.SECONDS).body())

        val report = run.finish()
        assertEquals(listOf("GET /later", "200 OK"), report.scenario("GET /later").labels, report.text)
        assertEquals("success", report.scenarios.single().status)
    }

    @Test
    fun `a body cut short by the caller is the 400 Spring replied, and the scenario is not left running`() {
        run.on()
        val port = serve()
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.setSoLinger(true, 0)
            socket.getOutputStream().write(
                "POST /echo HTTP/1.1\r\nHost: localhost\r\nContent-Type: text/plain\r\nContent-Length: 10\r\n\r\nhello".toByteArray(),
            )
            socket.getOutputStream().flush()
            Thread.sleep(200)
        }

        val report = run.finish()
        assertEquals(0, SpringScenarios.appsInFlight())
        val drawn = report.scenario("POST /echo")
        assertEquals(listOf("POST /echo", "400 Bad Request"), drawn.labels, drawn.json)
        assertEquals("success", drawn.status, drawn.json)
    }
}
