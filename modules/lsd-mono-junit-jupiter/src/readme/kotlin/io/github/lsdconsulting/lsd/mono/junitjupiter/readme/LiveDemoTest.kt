package io.github.lsdconsulting.lsd.mono.junitjupiter.readme

import io.github.lsdconsulting.lsd.mono.junitjupiter.LsdExtension
import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.domain.MessageType
import io.github.lsdconsulting.lsd.mono.jvm.domain.ParticipantType.ACTOR
import io.github.lsdconsulting.lsd.mono.jvm.domain.ParticipantType.BOUNDARY
import io.github.lsdconsulting.lsd.mono.jvm.domain.ParticipantType.DATABASE
import io.github.lsdconsulting.lsd.mono.jvm.domain.ParticipantType.PARTICIPANT
import io.github.lsdconsulting.lsd.mono.jvm.domain.ParticipantType.QUEUE
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/**
 * The demo behind the "Live from your tests" GIF in the LSD Studio README (#204 slice 3).
 * `:modules:lsd-mono-junit-jupiter:liveDemoGif` starts LSD Studio, runs this class and records the
 * report page as the arrows arrive. It is slow on purpose: each step waits [pauseMs], so the viewer
 * sees the report grow a step at a time.
 *
 * It lives in the `readme` source set, so it is in no shipped jar and no ordinary test run. It
 * streams to Studio only when `lsd.mono.studio.url` (or `LSD_MONO_STUDIO_URL`) is set, as any test does.
 *
 * The first test is a happy path, which is what the GIF shows. The second has a declined card (402
 * replies), so an error-path clip can be recorded later.
 */
@ExtendWith(LsdExtension::class)
@DisplayName("Checkout service tests")
class LiveDemoTest {
    private val lsd = LsdContext.instance

    @Test
    @DisplayName("a customer pays for their basket")
    fun pays() {
        declareParticipants()
        step("Customer", "Web Shop", "click Place order", "show order form")
        step("Web Shop", "Orders", "POST /orders", "201 Created")
        step("Orders", "Orders DB", "load basket", "2 lines")
        step("Orders", "Orders DB", "reserve stock", "reserved")
        step("Orders", "Payments", "authorise £24.00", "authorised")
        step("Orders", "Orders DB", "mark order paid", "1 row")
        pause()
        lsd.message("Orders", "Order events", "order.paid", type = MessageType.ASYNCHRONOUS)
    }

    @Test
    @DisplayName("a declined card fails the checkout")
    fun declined() {
        declareParticipants()
        step("Customer", "Web Shop", "click Place order", "show order form")
        step("Web Shop", "Orders", "POST /orders", "402 Payment Required")
        step("Orders", "Payments", "authorise £18.00", "402 do_not_honour")
    }

    /**
     * One step of the demo: a pause, then a call and its reply together. The live view shows a call
     * only once it is answered, so each step adds a call and its reply, one pause after the last step.
     */
    private fun step(
        from: String,
        to: String,
        label: String,
        reply: String,
    ) {
        pause()
        lsd.call(from, to, label).reply(reply)
    }

    /**
     * Declares the lanes at the start of each test, with each lane's id equal to its name. LSD
     * Studio names a lane from the scenario's start, and a lane that first appears later shows under
     * its id in the live view, so an id that reads as the name keeps "Orders DB" on screen instead
     * of "orders-db".
     */
    private fun declareParticipants() {
        lsd.addParticipants(
            ACTOR.called("Customer"),
            BOUNDARY.called("Web Shop"),
            PARTICIPANT.called("Orders", id = "Orders", colour = "#2563eb"),
            PARTICIPANT.called("Payments", id = "Payments", colour = "#16a34a"),
            DATABASE.called("Orders DB", id = "Orders DB"),
            QUEUE.called("Order events", id = "Order events"),
        )
    }

    private fun pause() {
        Thread.sleep(pauseMs)
    }

    private companion object {
        /** Milliseconds between steps: `lsd.demo.pauseMs`, 400 by default. */
        val pauseMs: Long = parsePauseMs(System.getProperty("lsd.demo.pauseMs"))

        /** `lsd.demo.pauseMs` as milliseconds, 400 when it is not set. A bad value is an error, not a silent 400. */
        internal fun parsePauseMs(value: String?): Long {
            if (value == null) return 400
            val ms = value.toLongOrNull()
            require(ms != null && ms >= 0) { "lsd.demo.pauseMs must be a whole number of milliseconds, 0 or more, but was '$value'" }
            return ms
        }
    }
}
