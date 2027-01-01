package io.github.lsdconsulting.lsd.mono.springboot.appmode

import io.github.lsdconsulting.lsd.mono.jvm.ExperimentalLsdStudioApi
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.web.server.context.WebServerApplicationContext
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

/**
 * App mode (#225) in a Spring app: each request nothing else owns is a scenario of its own. The same
 * behaviour on both stacks, so they cannot drift apart: a subclass says how to boot its stack's app
 * (whose controllers answer the same paths) and adds what only it has.
 */
@OptIn(ExperimentalLsdStudioApi::class)
abstract class AppModeContract {
    @TempDir
    lateinit var out: Path

    protected lateinit var run: AppModeRun
    private lateinit var inventory: com.sun.net.httpserver.HttpServer
    protected var app: ConfigurableApplicationContext? = null
    protected val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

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

    protected abstract val appClass: Class<*>

    protected abstract val webType: WebApplicationType

    /** What a scheduled job would do: a call to the inventory, on this thread, outside any request. */
    protected abstract fun background(app: ConfigurableApplicationContext)

    protected fun serve(): Int {
        val context =
            SpringApplicationBuilder(appClass)
                .web(webType)
                .properties("server.port=0", "spring.main.banner-mode=off", "logging.level.root=WARN")
                .run()
        app = context
        return (context as WebServerApplicationContext).webServer!!.port
    }

    protected fun get(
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

    protected fun fetch(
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
        val reply = get(port, "/held")
        Gates.of("held").awaitEntered()
        // A scheduled job, or startup work: outside any request, while one request is in flight.
        background(app!!)
        val thread = Thread { run.lsd.call("Job", "Database", "a background query") }
        thread.start()
        thread.join()
        Gates.of("held").release()
        reply.get(25, TimeUnit.SECONDS)

        val report = run.finish()
        assertEquals(listOf("GET /held", "Background work"), report.titles, report.text)
        assertTrue("a background query" in report.scenario("Background work").labels, report.text)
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
        assertEquals("IllegalStateException", drawn.error?.string("headline"), drawn.json)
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
            socket.soTimeout = 5_000
            // On WebFlux the first bytes are the reply's headers, sent before the stream's first event, and a caller
            // that goes away before that event is drawn as the caller going away before the app replied. So read on
            // until an event has arrived, and the caller goes away mid-stream.
            val buffer = ByteArray(256)
            val received = StringBuilder()
            val started = { if (webType == WebApplicationType.REACTIVE) "data:" in received else received.isNotEmpty() }
            while (!started()) {
                val read = socket.getInputStream().read(buffer)
                assertTrue(read > 0, "the stream started")
                received.append(String(buffer, 0, read, Charsets.UTF_8))
            }
        }
        // The next send after the reset fails, and that ends the request.
        run.awaitFrames("scenario.end", 1)

        val report = run.finish()
        val drawn = report.scenario("GET /forever")
        assertEquals("warn", drawn.status, report.text)
        // On WebFlux the reply is cut short without the exchange being cancelled, which is drawn as a cut reply;
        // on servlet the failed send is the caller going away.
        val why = if (webType == WebApplicationType.REACTIVE) "The reply was cut short before its end." else "The caller went away before the app replied."
        assertEquals(why, drawn.description, drawn.json)
        assertTrue(report.scenarios.none { it.status == "error" }, report.text)
    }

    @Test
    fun `an exception the app maps to a 404 is drawn as the 404 the client got, and is not an error`() {
        run.on()
        val port = serve()
        assertEquals(404, fetch(port, "/missing").statusCode())

        val report = run.finish()
        val drawn = report.scenario("GET /missing")
        assertEquals(listOf("GET /missing", "404 Not Found"), drawn.labels, drawn.json)
        assertEquals("success", drawn.status, drawn.json)
    }

    @Test
    fun `a plain 500 reply is an error, and a 499 is not`() {
        run.on()
        val port = serve()
        assertEquals(500, fetch(port, "/status/500").statusCode())
        assertEquals(499, fetch(port, "/status/499").statusCode())

        val report = run.finish()
        val error = report.scenario("GET /status/500")
        assertEquals("error", error.status, error.json)
        assertEquals("Server error", error.error?.string("headline"), error.json)
        assertEquals("The app replied 500 Internal Server Error", error.error?.string("message"), error.json)
        assertEquals("success", report.scenario("GET /status/499").status, report.text)
    }

    @Test
    fun `a capture made while no request is in flight is not drawn into the next request`() {
        run.on()
        val port = serve()
        assertEquals(200, fetch(port, "/orders").statusCode())
        run.awaitSettled()
        // An idle app: a scheduled job, on a plain thread, between requests.
        val thread = Thread { run.lsd.call("Job", "Database", "an idle background query") }
        thread.start()
        thread.join()
        assertEquals(404, fetch(port, "/gone").statusCode())

        val report = run.finish()
        assertEquals(listOf("GET /orders", "Background work", "GET /gone"), report.titles, report.text)
        assertEquals(listOf("an idle background query"), report.scenario("Background work").labels, report.text)
        assertEquals(listOf("GET /gone", "404 Not Found"), report.scenario("GET /gone").labels, report.text)
    }

    protected companion object {
        const val HELD = 6
        const val STRESS = 16
        const val WAVES = 4
    }
}
