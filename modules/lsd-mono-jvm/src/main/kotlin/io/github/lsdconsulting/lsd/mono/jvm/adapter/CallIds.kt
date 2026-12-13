@file:OptIn(InternalLsdApi::class)

package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import java.util.concurrent.ThreadLocalRandom

/** What every HTTP adapter draws a call with: its ids, labels and default participants. */
@InternalLsdApi
public object CallIds {
    /** Clock source for every event an adapter captures: one JVM, one clock. */
    public const val SOURCE: String = "jvm"

    /** Who a request comes from, or a call is made by, when nothing else says: a test calling the app. */
    public const val DEFAULT_CLIENT: String = "Client"

    /** The app on the diagram when it is not named. */
    public const val DEFAULT_APP: String = "App"

    /** A fresh span or call id: 16 hex digits. */
    public fun newId(): String = "%016x".format(ThreadLocalRandom.current().nextLong())

    /** `lsd-scenario`, `lsd-caller` and the rest are ours: plumbing, never drawn as the app's headers. */
    public fun isOwnHeader(name: String): Boolean = name.startsWith("lsd-", ignoreCase = true)

    /** `201 Created`, or `599` when the status has no reason phrase. */
    public fun statusLabel(
        code: Int,
        reason: String?,
    ): String = if (reason.isNullOrBlank()) code.toString() else "$code $reason"

    /** `GET /orders?page=2`; an empty path is `/`. */
    public fun label(
        method: String,
        path: String,
        query: String,
    ): String = "$method ${path.ifEmpty { "/" }}${if (query.isEmpty()) "" else "?$query"}"

    /** Milliseconds since [t0], a [System.nanoTime]. */
    public fun elapsedMs(t0: Long): Double = (System.nanoTime() - t0) / 1_000_000.0
}
