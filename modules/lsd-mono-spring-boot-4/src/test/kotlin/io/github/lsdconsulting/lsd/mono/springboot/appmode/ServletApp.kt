package io.github.lsdconsulting.lsd.mono.springboot.appmode

import com.sun.net.httpserver.HttpServer
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.context.annotation.Import
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.client.RestClient
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.net.InetSocketAddress
import java.util.concurrent.Callable

/** A plain Spring MVC app with no LSD code in it: what app mode draws. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
@Import(ServletShop::class)
class ServletApp

/** The port of the inventory service the shop calls, which the test sets. */
object Inventory {
    @Volatile var port: Int = 0

    /** An inventory service answering every stock check. */
    fun start(): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/stock") { exchange ->
                val body = """{"available":true}""".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
            port = address.port
        }
}

/** Shared by both stacks' apps: answered as a 404 by `@ResponseStatus`. */
@ResponseStatus(HttpStatus.NOT_FOUND)
class OrderMissing : RuntimeException("no such order")

@RestController
class ServletShop(
    builder: RestClient.Builder,
) {
    private val inventory = builder.build()

    /** Called by the test on a plain thread, as a scheduled job would. */
    fun background(): String = stock("background")

    private fun stock(sku: String): String = inventory
        .get()
        .uri("http://127.0.0.1:${Inventory.port}/stock/$sku")
        .retrieve()
        .body(String::class.java)!!

    @GetMapping("/orders", produces = ["application/json"])
    fun orders(): String = """{"orders":[]}"""

    @GetMapping("/items/{id}")
    fun item(
        @PathVariable("id") id: String,
    ): String {
        Gates.of("item-$id").pass()
        return "item $id"
    }

    @GetMapping("/boom")
    fun boom(): String = throw IllegalStateException("boom")

    @GetMapping("/unavailable")
    fun unavailable(): ResponseEntity<String> = ResponseEntity.status(503).body("down")

    @GetMapping("/gone")
    fun gone(): ResponseEntity<String> = ResponseEntity.status(404).body("no such order")

    /** An exception the app's own error handling answers as a 404. */
    @GetMapping("/missing")
    fun missing(): String = throw OrderMissing()

    @GetMapping("/status/{code}")
    fun status(
        @PathVariable("code") code: Int,
    ): ResponseEntity<String> = ResponseEntity.status(code).body("status $code")

    @PostMapping("/echo")
    fun echo(
        @RequestBody body: String,
    ): String = body

    @GetMapping("/stock", produces = ["application/json"])
    fun stock(): String = stock("sku-1")

    /** Held until the test releases it, then sent from this request's own handler thread. */
    @GetMapping("/held")
    fun held(): String {
        Gates.of("held").pass()
        return "held"
    }

    /** The reply is written by another thread, once the test lets it. */
    @GetMapping("/later")
    fun later(): Callable<String> =
        Callable {
            Gates.of("later").pass()
            "later"
        }

    /** An event stream: the handler returns at once, and the events are sent by another thread. */
    @GetMapping("/stream")
    fun stream(): SseEmitter {
        val emitter = SseEmitter(30_000L)
        Thread {
            Gates.of("stream").pass()
            emitter.send("one")
            emitter.send("two")
            emitter.complete()
        }.start()
        return emitter
    }

    /** An event stream that never ends by itself: it sends until the client has gone. */
    @GetMapping("/forever")
    fun forever(): SseEmitter {
        val emitter = SseEmitter(60_000L)
        Thread {
            try {
                while (true) {
                    emitter.send("tick")
                    Thread.sleep(20)
                }
            } catch (e: Exception) {
                emitter.completeWithError(e)
            }
        }.start()
        return emitter
    }
}
