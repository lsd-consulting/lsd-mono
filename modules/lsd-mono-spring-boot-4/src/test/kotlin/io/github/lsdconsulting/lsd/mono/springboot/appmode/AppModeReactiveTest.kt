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

/** App mode (#225) in a WebFlux app. */
@OptIn(ExperimentalLsdStudioApi::class)
@LsdTestConfig(deterministicIds = true)
class AppModeReactiveTest : AppModeContract() {
    override val appClass: Class<*> = ReactiveApp::class.java
    override val webType = WebApplicationType.REACTIVE

    override fun background(app: ConfigurableApplicationContext) {
        app.getBean(ReactiveShop::class.java).background()
    }

    @Test
    fun `a caller that resets while sending its body ends the scenario as a warning and leaves nothing in flight`() {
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
        assertEquals("warn", report.scenario("POST /echo").status, report.text)
    }

    @Test
    fun `a caller that closes while sending its body ends the scenario as a warning and leaves nothing in flight`() {
        run.on()
        val port = serve()
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.getOutputStream().write(
                "POST /echo HTTP/1.1\r\nHost: localhost\r\nContent-Type: text/plain\r\nContent-Length: 10\r\n\r\nhello".toByteArray(),
            )
            socket.getOutputStream().flush()
            Thread.sleep(200)
            socket.shutdownOutput()
            Thread.sleep(200)
        }

        val report = run.finish()
        assertEquals(0, SpringScenarios.appsInFlight())
        assertEquals("warn", report.scenario("POST /echo").status, report.text)
    }
}
