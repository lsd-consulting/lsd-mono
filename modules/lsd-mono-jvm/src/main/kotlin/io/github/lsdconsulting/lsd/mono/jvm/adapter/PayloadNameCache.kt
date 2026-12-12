@file:OptIn(InternalLsdApi::class)

package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * The class each WebSocket message was written from, recorded by an adapter's labelling converter
 * or lens, so the arrow is labelled `PriceChanged` rather than `text message`. Looked up by the
 * message's kind (text or binary, in the framework's own words), length and SHA-256, so it holds in
 * this JVM at either end of the socket, in memory or over a real one. Bytes written from two
 * different classes name neither. Holds the [MAX_ENTRIES] messages most recently written or looked
 * up, up to [MAX_BYTES] each; about 100 bytes are held per message, whatever its size.
 */
@InternalLsdApi
public class PayloadNameCache {
    private val names =
        object : LinkedHashMap<String, String>(MAX_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > MAX_ENTRIES
        }

    /** Remembers [value]'s class for the [kind] message holding [payload]'s remaining bytes; [payload] is not moved. */
    public fun record(
        kind: String,
        payload: ByteBuffer,
        value: Any?,
    ) {
        val name = value?.let { nameOf(it.javaClass) } ?: return
        val key = keyOf(kind, payload) ?: return
        synchronized(names) { names[key] = names[key].let { if (it == null || it == name) name else AMBIGUOUS } }
    }

    public fun record(
        kind: String,
        payload: ByteArray,
        value: Any?,
    ): Unit = record(kind, ByteBuffer.wrap(payload), value)

    /** The class the [kind] message holding [payload]'s remaining bytes was written from, if one alone was. */
    public fun of(
        kind: String,
        payload: ByteBuffer,
    ): String? = keyOf(kind, payload)?.let { synchronized(names) { names[it] } }?.takeIf { it != AMBIGUOUS }

    public fun of(
        kind: String,
        payload: ByteArray,
    ): String? = of(kind, ByteBuffer.wrap(payload))

    /** `TEXT:17:<sha-256>`. */
    private fun keyOf(
        kind: String,
        payload: ByteBuffer,
    ): String? {
        val view = payload.duplicate()
        val length = view.remaining()
        if (length > MAX_BYTES) return null
        val digest = MessageDigest.getInstance("SHA-256").apply { update(view) }.digest()
        return kind + ":" + length + ":" + digest.joinToString("") { "%02x".format(it) }
    }

    @InternalLsdApi
    public companion object {
        public const val MAX_ENTRIES: Int = 512
        public const val MAX_BYTES: Int = 64 * 1024

        /** Stands for bytes more than one class was written as: the default label, not a guess. */
        private const val AMBIGUOUS = ""

        /** `PriceChanged`; none for an anonymous class, an array or primitive, or a JDK or Kotlin class (a String, List or Map). */
        public fun nameOf(type: Class<*>): String? {
            if (type.isArray || type.isPrimitive) return null
            val pkg = type.packageName
            if (pkg == "java" || pkg.startsWith("java.") || pkg == "kotlin" || pkg.startsWith("kotlin.")) return null
            return type.simpleName.takeIf { it.isNotEmpty() }
        }
    }
}
