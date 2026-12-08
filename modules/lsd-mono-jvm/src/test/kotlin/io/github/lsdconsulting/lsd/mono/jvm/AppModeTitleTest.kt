package io.github.lsdconsulting.lsd.mono.jvm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** App mode's rules for being on and for naming its report (#225), without a context or a Studio. */
class AppModeTitleTest {
    private fun mode(
        enabled: Boolean = true,
        url: String? = "ws://127.0.0.1:7357/ws/captures",
        name: String? = null,
        command: String? = null,
    ) = AppMode(studioUrl = { url }, enabled = { enabled }, appName = { name }, mainCommand = { command })

    @Test
    fun `it is on only when app mode is set and a Studio URL is too`() {
        assertTrue(mode().active())
        assertFalse(mode(enabled = false).active(), "mode off")
        assertFalse(mode(url = null).active(), "no Studio URL")
        assertFalse(mode(url = "  ").active(), "a blank Studio URL")
    }

    @Test
    fun `the title is the configured name, else the main class, else the jar, else Application`() {
        assertEquals("Orders", mode(name = " Orders ", command = "com.acme.AppKt").reportTitle())
        assertEquals("App", mode(command = "com.acme.AppKt arg1 arg2").reportTitle(), "the Kotlin file class loses its Kt")
        assertEquals("OrderService", mode(command = "com.acme.OrderService").reportTitle())
        assertEquals("orders-1.2.0", mode(command = "/opt/apps/orders-1.2.0.jar --port 8080").reportTitle())
        assertEquals("Application", mode(command = null).reportTitle())
        assertEquals("Application", mode(name = " ", command = "").reportTitle())
    }
}
