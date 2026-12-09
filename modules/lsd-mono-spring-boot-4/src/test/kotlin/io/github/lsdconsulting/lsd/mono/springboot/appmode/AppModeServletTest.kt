package io.github.lsdconsulting.lsd.mono.springboot.appmode

import io.github.lsdconsulting.lsd.mono.jvm.ExperimentalLsdStudioApi
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** App mode (#225) in a Spring MVC app: each request nothing else owns is a scenario of its own. */
@OptIn(ExperimentalLsdStudioApi::class)
@LsdTestConfig(deterministicIds = true)
class AppModeServletTest {
    @TempDir
    lateinit var out: Path

    private lateinit var run: AppModeRun
    private lateinit var inventory: com.sun.net.httpserver.HttpServer
    private var app: ConfigurableApplicationContext? = null
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    @BeforeEach
    fun start() {
        Gates.reset()
        run = AppModeRun(out)
        inventory = Inventory.start()
    }

    @AfterEach
    fun stop() {
        // A request still held would block shutdown.
        listOf("item-1", "item-2", "item-3", "item-4", "item-5", "item-6", "held", "later", "stream").forEach { Gates.of(it).release() }
        app?.close()
        inventory.stop(0)
        run.close()
        Gates.reset()
    }

    private fun serve(): Int {
        val context =
            SpringApplicationBuilder(ServletApp::class.java)
                .web(WebApplicationType.SERVLET)
                .properties("server.port=0", "spring.main.banner-mode=off", "logging.level.root=WARN")
                .run()
        app = context
        return (context as ServletWebServerApplicationContext).webServer!!.port
    }

    private fun get(
        port: Int,
        path: String,
    ): CompletableFuture<HttpResponse<String>> =
        client.sendAsync(
            HttpRequest
                .newBuilder(URI("http://127.0.0.1:$port$path"))
                .timeout(Duration.ofSeconds(20))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun fetch(
        port: Int,
        path: String,
    ): HttpResponse<String> = get(port, path).get(25, TimeUnit.SECONDS)

    @Test
    fun `each request is a scenario titled by its method and path, with the request and the reply`() {
        run.on()
        val port = serve()
        assertEquals("""{"orders":[]}""", fetch(port, "/orders?page=2").body())

        val report = run.finish()
        assertEquals(listOf("GET /orders"), report.titles, report.text)
        val drawn = report.scenario("GET /orders")
        assertEquals(listOf("GET /orders?page=2", "200 OK"), drawn.labels, drawn.json)
        assertEquals("success", report.scenarios.single().status)
        assertEquals(listOf("hello", "scenario.start", "event", "event", "scenario.end", "report.done"), run.studio.types())
        assertEquals(
            "Shop app",
            run.studio
                .of("hello")
                .single()
                .string("title"),
        )
        assertEquals(
            "GET /orders",
            run.studio
                .of("scenario.start")
                .single()
                .string("title"),
        )
    }

    @Test
    fun `with app mode off a request nobody owns is not drawn, and Studio hears nothing`() {
        run.on(mode = false)
        val port = serve()
        assertEquals("""{"orders":[]}""", fetch(port, "/orders").body())

        assertTrue(run.wroteNothing(), "no report is written")
        assertEquals(emptyList<String>(), run.studio.frames)
    }

    @Test
    fun `app mode without a Studio URL is off`() {
        run.on()
        System.clearProperty(io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties.STUDIO_URL)
        val port = serve()
        assertEquals("""{"orders":[]}""", fetch(port, "/orders").body())
        assertTrue(run.wroteNothing())
    }

    @Test
    fun `requests that arrive one after another, while the one before is still in flight, each get a scenario of their own`() {
        run.on()
        val port = serve()
        // Each request is inside its handler before the next one is sent.
        val replies =
            (1..HELD).map { id ->
                get(port, "/items/$id").also { Gates.of("item-$id").awaitEntered() }
            }
        (1..HELD).forEach { Gates.of("item-$it").release() }
        assertEquals((1..HELD).map { "item $it" }, replies.map { it.get(25, TimeUnit.SECONDS).body() })

        val report = run.finish()
        assertEquals((1..HELD).map { "GET /items/$it" }.sorted(), report.titles.sorted(), report.text)
        (1..HELD).forEach { id ->
            assertEquals(listOf("GET /items/$id", "200 OK"), report.scenario("GET /items/$id").labels, report.text)
        }
    }

    @Test
    fun `many concurrent requests, in waves, each get a scenario of their own`() {
        run.on()
        val port = serve()
        repeat(WAVES) { wave ->
            val replies = (1..STRESS).map { n -> get(port, "/orders?n=${wave * STRESS + n}") }
            replies.forEach { assertEquals(200, it.get(25, TimeUnit.SECONDS).statusCode()) }
        }

        val report = run.finish()
        assertEquals(WAVES * STRESS, report.titles.size, report.titles.toString())
        report.scenarios.forEach { drawn ->
            assertEquals(2, drawn.labels.size, drawn.json)
            assertTrue(drawn.labels[0].startsWith("GET /orders?n="), drawn.json)
            assertEquals("200 OK", drawn.labels[1], drawn.json)
        }
        assertEquals(
            WAVES * STRESS,
            report.scenarios
                .flatMap { it.labels }
                .filter { it.startsWith("GET ") }
                .toSet()
                .size,
            "every request drawn once",
        )
    }

    @Test
    fun `a background call and a plain-thread capture are not drawn into the only request in flight`() {
        run.on()
        val port = serve()
        val shop = app!!.getBean(ServletShop::class.java)
        val reply = get(port, "/held")
        Gates.of("held").awaitEntered()
        // A scheduled job, or startup work: outside any request, while one request is in flight.
        shop.background()
        val thread = Thread { run.lsd.call("Job", "Database", "a background query") }
        thread.start()
        thread.join()
        Gates.of("held").release()
        reply.get(25, TimeUnit.SECONDS)

        val report = run.finish()
        assertEquals(listOf("GET /held"), report.titles, report.text)
        assertEquals(listOf("GET /held", "200 OK"), report.scenario("GET /held").labels, report.text)
    }

    @Test
    fun `a call the handler makes goes under the request that made it`() {
        run.on()
        val port = serve()
        assertEquals("""{"available":true}""", fetch(port, "/stock").body())

        val report = run.finish()
        val labels = report.scenario("GET /stock").labels
        assertEquals("GET /stock", labels.first(), labels.toString())
        assertEquals("200 OK", labels.last(), labels.toString())
        assertEquals(listOf("GET /stock", "GET /stock/sku-1", "200 OK", "200 OK"), labels, labels.toString())
    }

    @Test
    fun `an exception that fails the request makes an error scenario`() {
        run.on()
        val port = serve()
        assertEquals(500, fetch(port, "/boom").statusCode())

        val report = run.finish()
        val drawn = report.scenario("GET /boom")
        assertEquals("error", drawn.status, drawn.json)
        assertEquals(listOf("GET /boom", "500 Server Error"), drawn.labels.map { it.replace("Internal Server Error", "Server Error") }, drawn.json)
        assertTrue(drawn.json.contains("IllegalStateException") || drawn.json.contains("boom"), drawn.json)
    }

    @Test
    fun `a 5xx reply is an error scenario, and a 404 is not`() {
        run.on()
        val port = serve()
        assertEquals(503, fetch(port, "/unavailable").statusCode())
        assertEquals(404, fetch(port, "/gone").statusCode())

        val report = run.finish()
        assertEquals("error", report.scenario("GET /unavailable").status, report.text)
        assertEquals("success", report.scenario("GET /gone").status, report.text)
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
    fun `an event stream is completed once it has ended`() {
        run.on()
        val port = serve()
        val reply = get(port, "/stream")
        Gates.of("stream").awaitEntered()
        Thread.sleep(300)
        assertEquals(emptyList<String>(), run.studio.types().filter { it == "scenario.end" })
        Gates.of("stream").release()
        assertTrue(reply.get(25, TimeUnit.SECONDS).body().contains("one"))

        val report = run.finish()
        val drawn = report.scenario("GET /stream")
        assertEquals("GET /stream", drawn.labels.first(), drawn.json)
        assertEquals("200 OK", drawn.labels.last(), drawn.json)
        assertEquals("success", drawn.status)
    }

    @Test
    fun `a caller that goes away mid-stream ends the scenario as a warning`() {
        run.on()
        val port = serve()
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.setSoLinger(true, 0)
            socket.getOutputStream().write("GET /forever HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n\r\n".toByteArray())
            socket.getOutputStream().flush()
            val buffer = ByteArray(256)
            assertTrue(socket.getInputStream().read(buffer) > 0, "the stream started")
        }
        // The next send after the reset fails, and that ends the request.
        run.awaitFrames("scenario.end", 1)

        val report = run.finish()
        assertEquals("warn", report.scenario("GET /forever").status, report.text)
        assertFalse(report.text.contains("\"status\":\"error\""), report.text)
    }

    private companion object {
        const val HELD = 6
        const val STRESS = 16
        const val WAVES = 4
    }
}
