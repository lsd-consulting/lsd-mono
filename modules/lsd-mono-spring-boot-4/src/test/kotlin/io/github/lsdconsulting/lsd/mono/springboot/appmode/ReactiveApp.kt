package io.github.lsdconsulting.lsd.mono.springboot.appmode

import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.context.annotation.Import
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import java.time.Duration

/** A plain WebFlux app with no LSD code in it: what app mode draws. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
@Import(ReactiveShop::class)
class ReactiveApp

@RestController
class ReactiveShop(
    builder: WebClient.Builder,
) {
    private val inventory = builder.build()

    /** Called by the test on a plain thread, as a scheduled job would. */
    fun background(): String = stock("background").block(Duration.ofSeconds(10))!!

    private fun stock(sku: String): Mono<String> = inventory
        .get()
        .uri(
            "http://127.0.0.1:${Inventory.port}/stock/$sku",
        ).retrieve()
        .bodyToMono(String::class.java)

    /** Waits at a gate without blocking the event loop. */
    private fun <T : Any> gated(
        name: String,
        value: T,
    ): Mono<T> = Mono.fromCallable { Gates.of(name).pass() }.subscribeOn(Schedulers.boundedElastic()).thenReturn(value)

    @GetMapping("/orders", produces = ["application/json"])
    fun orders(): Mono<String> = Mono.just("""{"orders":[]}""")

    @GetMapping("/items/{id}")
    fun item(
        @PathVariable("id") id: String,
    ): Mono<String> = gated("item-$id", "item $id")

    @GetMapping("/boom")
    fun boom(): Mono<String> = Mono.error(IllegalStateException("boom"))

    @GetMapping("/unavailable")
    fun unavailable(): Mono<ResponseEntity<String>> = Mono.just(ResponseEntity.status(503).body("down"))

    @GetMapping("/gone")
    fun gone(): Mono<String> = Mono.error(ResponseStatusException(HttpStatus.NOT_FOUND, "no such order"))

    @GetMapping("/missing")
    fun missing(): Mono<String> = Mono.error(OrderMissing())

    @GetMapping("/status/{code}")
    fun status(
        @PathVariable("code") code: Int,
    ): Mono<ResponseEntity<String>> = Mono.just(ResponseEntity.status(code).body("status $code"))

    @PostMapping("/echo")
    fun echo(
        @RequestBody body: String,
    ): Mono<String> = Mono.just(body)

    @GetMapping("/stock", produces = ["application/json"])
    fun stock(): Mono<String> = stock("sku-1")

    @GetMapping("/held")
    fun held(): Mono<String> = gated("held", "held")

    /** An event stream that starts when the test lets it. */
    @GetMapping("/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun stream(): Flux<String> = gated("stream", "one").flatMapMany { Flux.just(it, "two") }

    /** An event stream that never ends by itself: it sends until the client has gone. */
    @GetMapping("/forever", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun forever(): Flux<String> = Flux.interval(Duration.ofMillis(20)).onBackpressureDrop().map { "tick $it" }
}
