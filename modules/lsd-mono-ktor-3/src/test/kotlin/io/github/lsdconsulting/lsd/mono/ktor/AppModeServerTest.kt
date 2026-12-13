package io.github.lsdconsulting.lsd.mono.ktor

import io.github.lsdconsulting.lsd.mono.jvm.ExperimentalLsdStudioApi
import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.jvm.testing.ReportJson
import io.github.lsdconsulting.lsd.mono.jvm.testing.finishAppRun
import io.github.lsdconsulting.lsd.mono.ktor.Scenarios.lsd
import io.github.lsdconsulting.lsd.mono.ktor.fixture.FakeStudio
import io.github.lsdconsulting.lsd.mono.ktor.fixture.LivePrices.prices
import io.github.lsdconsulting.lsd.mono.ktor.fixture.PriceChanged
import io.github.lsdconsulting.lsd.mono.ktor.fixture.PriceMessages
import io.github.lsdconsulting.lsd.mono.ktor.fixture.Subscribe
import io.ktor.client.plugins.websocket.receiveDeserialized
import io.ktor.client.plugins.websocket.sendSerialized
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.ClosedByteChannelException
import io.ktor.utils.io.writeFully
import io.ktor.websocket.CloseReason
import io.ktor.websocket.close
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.path.extension
import kotlin.io.path.name
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.cio.CIO as ServerCIO

/** App mode (#225): with it on, the server plugin makes a scenario of each request nothing else owns. */
@OptIn(InternalLsdApi::class, ExperimentalLsdStudioApi::class)
@LsdTestConfig(deterministicIds = true)
class AppModeServerTest {
    @TempDir
    lateinit var out: Path

    private lateinit var studio: FakeStudio

    @BeforeEach
    fun start() {
        lsd.clear()
        studio = FakeStudio()
    }

    @AfterEach
    fun stop() {
        studio.close()
        lsd.clear()
    }

    private fun appOn(mode: Boolean = true) {
        System.setProperty(LsdProperties.OUTPUT_DIR, out.toString())
        System.setProperty(LsdProperties.STUDIO_URL, studio.url)
        System.setProperty(LsdProperties.APP_MODE, mode.toString())
        System.setProperty(LsdProperties.APP_NAME, "Shop app")
    }

    /** Ends the run as the exit hook would, and reads the report it wrote. */
    private fun finish(): ReportJson {
        finishAppRun(lsd)
        val files = Files.list(out).use { all -> all.filter { it.name.endsWith("-report.json") }.toList() }
        assertEquals(1, files.size, "one app report in ${Files.list(out).use { it.map(Path::name).toList() }}")
        return ReportJson.read(files.single())
    }

    private fun awaitFrame(type: String) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (studio.of(type).isEmpty()) {
            check(System.nanoTime() < until) { "no $type frame from the app: ${studio.types()}" }
            Thread.sleep(10)
        }
    }

    private fun ApplicationTestBuilder.shop(block: io.ktor.server.routing.Routing.() -> Unit) {
        application {
            install(Lsd) { app = "Shop" }
            routing(block)
        }
    }

    @Test
    fun `each request is a scenario titled by its method and path, with the request and the reply`() {
        appOn()
        testApplication {
            shop { get("/orders") { call.respondText("""{"orders":[]}""", ContentType.Application.Json) } }
            assertEquals("""{"orders":[]}""", client.get("/orders?page=2").bodyAsText())
        }

        val report = finish()
        assertEquals(listOf("GET /orders"), report.titles, report.text)
        val drawn = report.scenario("GET /orders")
        assertEquals(listOf("GET /orders?page=2", "200 OK"), drawn.labels, drawn.json)
        assertEquals(
            "success",
            report.scenarios
                .single()
                .status,
        )
        assertEquals(listOf("hello", "scenario.start", "event", "event", "scenario.end", "report.done"), studio.types())
        assertEquals("Shop app", studio.of("hello").single().string("title"))
        assertEquals("GET /orders", studio.of("scenario.start").single().string("title"))
    }

    @Test
    fun `with app mode off a request nobody owns is not drawn, and Studio hears nothing`() {
        appOn(mode = false)
        testApplication {
            shop { get("/orders") { call.respondText("[]") } }
            assertEquals("[]", client.get("/orders").bodyAsText())
        }

        finishAppRun(lsd)
        assertTrue(Files.list(out).use { files -> files.noneMatch { it.extension == "json" } }, "no report is written")
        assertEquals(emptyList<String>(), studio.frames)
    }

    @Test
    fun `app mode without a Studio URL is off`() {
        System.setProperty(LsdProperties.OUTPUT_DIR, out.toString())
        System.setProperty(LsdProperties.APP_MODE, "true")
        System.clearProperty(LsdProperties.STUDIO_URL)
        testApplication {
            shop { get("/orders") { call.respondText("[]") } }
            assertEquals("[]", client.get("/orders").bodyAsText())
        }
        finishAppRun(lsd)
        assertTrue(Files.list(out).use { files -> files.noneMatch { it.extension == "json" } })
    }

    /** A gate each request waits at inside its handler, so the test decides when a request is in flight. */
    private class Gate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        suspend fun awaitEntered() = withTimeout(10_000) { entered.await() }
    }

    private fun io.ktor.server.routing.Routing.gated(
        path: String,
        gate: (String) -> Gate,
    ) = get(path) {
        val id = call.parameters["id"] ?: ""
        val gate = gate(id)
        gate.entered.complete(Unit)
        gate.release.await()
        call.respondText("item $id")
    }

    @Test
    fun `requests that arrive one after another, while the one before is still in flight, each get a scenario of their own`() {
        appOn()
        val gates = (1..COUNT).associateWith { Gate() }
        testApplication {
            shop { gated("/items/{id}") { id -> gates.getValue(id.toInt()) } }
            coroutineScope {
                // Each request is inside its handler before the next one is sent.
                val replies =
                    (1..COUNT).map { id ->
                        async { client.get("/items/$id").bodyAsText() }.also { gates.getValue(id).awaitEntered() }
                    }
                gates.values.forEach { it.release.complete(Unit) }
                assertEquals((1..COUNT).map { "item $it" }, replies.awaitAll())
            }
        }

        val report = finish()
        assertEquals((1..COUNT).map { "GET /items/$it" }.sorted(), report.titles.sorted(), report.text)
        (1..COUNT).forEach { id ->
            assertEquals(listOf("GET /items/$id", "200 OK"), report.scenario("GET /items/$id").labels)
        }
    }

    @Test
    fun `many concurrent requests, in waves, each get a scenario of their own`() {
        appOn()
        val count = STRESS
        testApplication {
            shop { gated("/items/{id}") { Gate().also { it.release.complete(Unit) } } }
            repeat(4) {
                coroutineScope {
                    val replies = (1..count).map { id -> async { client.get("/items/$id").bodyAsText() } }
                    assertEquals((1..count).map { "item $it" }, replies.awaitAll())
                }
            }
        }

        val report = finish()
        assertEquals(count, report.titles.toSet().size, report.titles.toString())
        (1..count).forEach { id ->
            val drawn = report.scenarios.filter { it.title == "GET /items/$id" }
            assertEquals(4, drawn.size, "one scenario per request")
            drawn.forEach { assertEquals(listOf("GET /items/$id", "200 OK"), it.labels, it.json) }
        }
    }

    @Test
    fun `a background call and a plain-thread capture are not drawn into the only request in flight`() {
        appOn()
        val gate = Gate()
        testApplication {
            externalServices {
                hosts("http://inventory") { routing { get("/stock/{sku}") { call.respondText("""{"available":true}""") } } }
            }
            val inventory = createClient { install(LsdClient) { target = "Inventory" } }
            shop { gated("/held/{id}") { gate } }
            coroutineScope {
                val reply = async { client.get("/held/1").bodyAsText() }
                gate.awaitEntered()
                // A scheduled job, or startup work: outside any request, while one request is in flight.
                inventory.get("http://inventory/stock/background").bodyAsText()
                val thread = Thread { lsd.call("Job", "Database", "a background query") }
                thread.start()
                thread.join()
                gate.release.complete(Unit)
                reply.await()
            }
        }

        val report = finish()
        assertEquals(listOf("GET /held/1", "Background work"), report.titles, report.text)
        assertTrue("a background query" in report.scenario("Background work").labels, report.text)
        assertEquals(listOf("GET /held/1", "200 OK"), report.scenario("GET /held/1").labels, report.text)
    }

    @Test
    fun `a capture made while no request is in flight is not drawn into the next request`() {
        appOn()
        testApplication {
            shop {
                get("/orders") { call.respondText("[]") }
                get("/next") { call.respondText("[]") }
            }
            client.get("/orders").bodyAsText()
            // An idle app: a scheduled job, on a plain thread, between requests.
            val thread = Thread { lsd.call("Job", "Database", "an idle background query") }
            thread.start()
            thread.join()
            client.get("/next").bodyAsText()
        }

        val report = finish()
        assertEquals(listOf("GET /orders", "Background work", "GET /next"), report.titles, report.text)
        assertEquals(listOf("an idle background query"), report.scenario("Background work").labels, report.text)
        assertEquals(listOf("GET /next", "200 OK"), report.scenario("GET /next").labels, report.text)
    }

    @Test
    fun `a call the handler makes after it has responded stays in the request's scenario`() {
        appOn()
        testApplication {
            externalServices {
                hosts("http://inventory") { routing { get("/stock/{sku}") { call.respondText("""{"available":true}""") } } }
            }
            val inventory = createClient { install(LsdClient) { target = "Inventory" } }
            shop {
                get("/orders/{sku}") {
                    call.respondText("""{"total":49.0}""")
                    inventory.get("http://inventory/stock/${call.parameters["sku"]}").bodyAsText()
                }
            }
            client.get("/orders/lamp-01")
        }

        val report = finish()
        assertEquals(
            listOf("GET /orders/lamp-01", "200 OK", "GET /stock/lamp-01", "200 OK"),
            report.scenario("GET /orders/lamp-01").labels,
            report.text,
        )
    }

    @Test
    fun `concurrent requests each get a scenario of their own, with only their own messages`() {
        appOn()
        val inside = java.util.concurrent.CountDownLatch(COUNT)
        val release = CompletableDeferred<Unit>()
        testApplication {
            shop {
                get("/items/{id}") {
                    inside.countDown()
                    // Every request is in flight before any replies.
                    release.await()
                    call.respondText("item ${call.parameters["id"]}")
                }
            }
            coroutineScope {
                val replies = (1..COUNT).map { id -> async { client.get("/items/$id").bodyAsText() } }
                val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (inside.count > 0) {
                    check(System.nanoTime() < until) { "only ${COUNT - inside.count} of $COUNT requests arrived" }
                    kotlinx.coroutines.delay(10)
                }
                release.complete(Unit)
                assertEquals((1..COUNT).map { "item $it" }, replies.awaitAll())
            }
        }

        val report = finish()
        assertEquals((1..COUNT).map { "GET /items/$it" }.sorted(), report.titles.sorted(), report.text)
        (1..COUNT).forEach { id ->
            val drawn = report.scenario("GET /items/$id")
            assertEquals(listOf("GET /items/$id", "200 OK"), drawn.labels, drawn.json)
        }
        assertEquals(COUNT, studio.of("scenario.start").size)
    }

    @Test
    fun `a request the app fails with an exception is an error scenario, and the exception still reaches Ktor`() {
        appOn()
        testApplication {
            shop { get("/boom") { error("the till is shut") } }
            assertEquals(HttpStatusCode.InternalServerError, client.get("/boom").status)
        }

        val report = finish()
        val scenario = report.scenarios.single()
        assertEquals("error", scenario.status, report.text)
        assertEquals("GET /boom", scenario.title)
        assertTrue(scenario.json.contains("the till is shut"), scenario.json)
        assertEquals(listOf("error"), studio.of("scenario.end").map { it.string("status") }, studio.types().toString())
    }

    @Test
    fun `an exception turned into a 500 reply by StatusPages is still an error scenario`() {
        appOn()
        testApplication {
            application {
                install(StatusPages) { exception<IllegalStateException> { call, _ -> call.respond(HttpStatusCode.InternalServerError, "sorry") } }
                install(Lsd) { app = "Shop" }
                routing { get("/boom") { error("the till is shut") } }
            }
            assertEquals(HttpStatusCode.InternalServerError, client.get("/boom").status)
        }

        val report = finish()
        assertEquals(
            "error",
            report.scenarios
                .single()
                .status,
            report.text,
        )
        assertEquals(listOf("GET /boom", "500 Internal Server Error"), report.scenario("GET /boom").labels)
    }

    @Test
    fun `a plain 500 reply is an error scenario that names the status the app replied`() {
        appOn()
        testApplication {
            shop { get("/broken") { call.respond(HttpStatusCode.InternalServerError) } }
            assertEquals(HttpStatusCode.InternalServerError, client.get("/broken").status)
        }

        val report = finish()
        val drawn = report.scenario("GET /broken")
        assertEquals("error", drawn.status, drawn.json)
        assertEquals("Server error", drawn.error?.string("headline"), drawn.json)
        assertEquals("The app replied 500 Internal Server Error", drawn.error?.string("message"), drawn.json)
    }

    @Test
    fun `a 4xx reply is a success, as the app did what it was asked`() {
        appOn()
        testApplication {
            shop { get("/missing") { call.respond(HttpStatusCode.NotFound) } }
            assertEquals(HttpStatusCode.NotFound, client.get("/missing").status)
        }

        assertEquals(
            "success",
            finish()
                .scenarios
                .single()
                .status,
        )
    }

    @Test
    fun `the app's own calls through the client plugin nest under the request's scenario`() {
        appOn()
        testApplication {
            externalServices {
                hosts("http://inventory") { routing { get("/stock/{sku}") { call.respondText("""{"available":true}""") } } }
            }
            val inventory = createClient { install(LsdClient) { target = "Inventory" } }
            shop { get("/orders/{sku}") { call.respondText(inventory.get("http://inventory/stock/${call.parameters["sku"]}").bodyAsText()) } }
            client.get("/orders/lamp-01")
        }

        val report = finish()
        assertEquals(listOf("GET /orders/lamp-01"), report.titles, report.text)
        assertEquals(
            listOf("GET /orders/lamp-01", "GET /stock/lamp-01", "200 OK", "200 OK"),
            report.scenario("GET /orders/lamp-01").labels,
        )
    }

    @Test
    fun `a request that names a running scenario joins it instead of beginning one`() {
        appOn()
        val owned = lsd.beginScenario(reportKey = "ktor-test", key = "owned", bindCurrentThread = false)
        testApplication {
            shop { get("/orders") { call.respondText("[]") } }
            client.get("/orders") { headers.append("lsd-scenario", owned.correlationId) }
        }

        assertEquals(emptyList<String?>(), studio.types().filter { it == "scenario.start" }, "no app scenario began")
        owned.complete("owned")
        assertEquals(listOf("GET /orders", "200 OK"), ReportJson.read(lsd.completeReport("owned", "ktor-test").reportJson).scenario("owned").labels)
    }

    @Test
    fun `a request after the run has ended is not drawn`() {
        appOn()
        testApplication {
            shop { get("/orders") { call.respondText("[]") } }
            client.get("/orders")
            finish()
            client.get("/orders")
        }

        assertEquals(1, studio.of("scenario.start").size)
    }

    @Test
    fun `a response that is streamed is complete before its scenario ends`() {
        appOn()
        testApplication {
            shop {
                get("/stream") {
                    call.respondTextWriter(ContentType.Text.Plain) {
                        write("one,")
                        flush()
                        write("two")
                    }
                }
            }
            assertEquals("one,two", client.get("/stream").bodyAsText())
        }

        val drawn = finish().scenario("GET /stream")
        assertEquals(listOf("GET /stream", "200 OK"), drawn.labels, drawn.json)
    }

    @Test
    fun `a WebSocket is one scenario, from the handshake to the close`() {
        appOn()
        val ended = CompletableDeferred<Unit>()
        testApplication {
            application { prices(ended = ended) }
            createClient { install(ClientWebSockets) { contentConverter = PriceMessages.converter } }.webSocket("/prices") {
                sendSerialized(Subscribe("lamp-01", ticks = 2))
                receiveDeserialized<PriceChanged>()
                receiveDeserialized<PriceChanged>()
                // Still open: the scenario is running.
                assertEquals(emptyList<String?>(), studio.types().filter { it == "scenario.end" })
                close(CloseReason(CloseReason.Codes.NORMAL, "done"))
            }
            withTimeout(5_000) { ended.await() }
            awaitFrame("scenario.end")
        }

        val drawn = finish().scenario("GET /prices")
        assertEquals(
            listOf("GET /prices", "101 Switching Protocols", "Subscribe", "PriceChanged", "PriceChanged", "close 1000 done"),
            drawn.labels,
            drawn.json,
        )
        assertEquals("success", drawn.status)
    }

    @Test
    fun `a call that is cancelled ends as a warning, not an error`() {
        appOn()
        testApplication {
            shop { get("/gone") { throw CancellationException("the caller went away") } }
            runCatching { client.get("/gone") }
        }

        assertEquals("warn", finish().scenario("GET /gone").status)
    }

    /** A request whose handler fails with [failure]; the scenario's status in the app report. */
    private fun statusOfFailedRequest(failure: () -> Throwable): String? {
        appOn()
        testApplication {
            shop { get("/fails") { throw failure() } }
            runCatching { client.get("/fails") }
        }
        return finish().scenario("GET /fails").status
    }

    @Test
    fun `a failure that is a cancellation ends as a warning`() {
        assertEquals("warn", statusOfFailedRequest { CancellationException("the caller went away") })
    }

    @Test
    fun `a failure that is a closed byte channel ends as a warning`() {
        assertEquals("warn", statusOfFailedRequest { ClosedByteChannelException() })
    }

    @Test
    fun `a failure that is Ktor's channel write exception ends as a warning`() {
        assertEquals(
            "warn",
            statusOfFailedRequest {
                ChannelWriteException("Cannot write to channel", IllegalStateException("no message that says the connection is gone"))
            },
        )
    }

    @Test
    fun `a failure that is an IOException saying the connection is gone ends as a warning, even as a cause`() {
        assertEquals("warn", statusOfFailedRequest { IllegalStateException("writing failed", java.io.IOException("Connection reset by peer")) })
    }

    @Test
    fun `a failure that is an IOException of another kind is an error`() {
        assertEquals("error", statusOfFailedRequest { java.io.IOException("No space left on device") })
    }

    @Test
    fun `a request path that is very long is kept short in the title`() {
        appOn()
        val path = "/" + "a".repeat(500)
        testApplication {
            shop { get("/{path...}") { call.respondText("[]") } }
            client.get(path)
        }

        assertEquals(listOf("GET $path".take(200)), finish().titles)
    }

    @Test
    fun `a streamed reply that fails after the handler has returned ends as a warning, not a success`() {
        appOn()
        testApplication {
            shop {
                get("/stream") {
                    call.respondBytesWriter(ContentType.Text.Plain) {
                        writeFully("part,".toByteArray())
                        flush()
                        error("the stream broke")
                    }
                }
            }
            runCatching { client.get("/stream").bodyAsText() }
        }

        val drawn = finish().scenario("GET /stream")
        assertEquals("warn", drawn.status, drawn.json)
    }

    @Test
    fun `a client that disconnects while the reply is streamed ends the scenario as a warning`() {
        appOn()
        val handlerDone = CompletableDeferred<Throwable?>()
        val server =
            embeddedServer(ServerCIO, port = 0) {
                install(Lsd) { app = "Shop" }
                routing {
                    get("/stream") {
                        try {
                            call.respondBytesWriter(ContentType.Text.Plain) {
                                repeat(400) {
                                    writeFully(ByteArray(64 * 1024) { 'x'.code.toByte() })
                                    flush()
                                    delay(5)
                                }
                            }
                            handlerDone.complete(null)
                        } catch (e: Throwable) {
                            handlerDone.complete(e)
                            throw e
                        }
                    }
                }
            }.start(wait = false)
        try {
            val port = runBlocking {
                server.engine
                    .resolvedConnectors()
                    .first()
                    .port
            }
            Socket("127.0.0.1", port).use { socket ->
                socket.getOutputStream().write("GET /stream HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                socket.getOutputStream().flush()
                val buffer = ByteArray(1024)
                assertTrue(socket.getInputStream().read(buffer) > 0, "the reply began")
                socket.setSoLinger(true, 0) // reset the connection, as a client that goes away
            }
            runBlocking { withTimeout(20_000) { handlerDone.await() } }
        } finally {
            server.stop(0, 0)
        }

        awaitFrame("scenario.end")
        val drawn = finish().scenario("GET /stream")
        assertEquals("warn", drawn.status, drawn.json)
    }

    private companion object {
        const val COUNT = 6
        const val STRESS = 48
    }
}
