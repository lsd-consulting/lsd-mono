package io.github.lsdconsulting.lsd.mono.springboot

import io.github.lsdconsulting.lsd.mono.jvm.adapter.BodyCapture
import io.github.lsdconsulting.lsd.mono.jvm.adapter.CallIds
import org.springframework.util.ClassUtils
import tools.jackson.databind.json.JsonMapper

/** A body as the inspector should show it: JSON as a tree when Jackson is there, else text. */
internal object Bodies {
    /** Bodies larger than this are not buffered or captured. */
    const val LIMIT: Int = BodyCapture.LIMIT

    private val jackson = ClassUtils.isPresent("tools.jackson.databind.json.JsonMapper", Bodies::class.java.classLoader)

    fun read(
        bytes: ByteArray,
        contentType: String?,
    ): Any? {
        if (bytes.isEmpty()) return null
        if (contentType != null && Streams.isMultipart(contentType)) Multipart.summary(bytes, contentType)?.let { return it }
        if (BodyCapture.isEventStream(contentType)) return SseTap().apply { copy(bytes) }.summary()
        if (jackson && contentType?.contains("json", ignoreCase = true) == true) {
            runCatching { return Json.parse(bytes) }
        }
        return bytes
    }

    /**
     * The first [LIMIT] bytes of a larger body: a multipart body lists the parts they hold, an
     * event stream the events; anything else is too large to show (null).
     */
    fun head(
        bytes: ByteArray,
        contentType: String?,
    ): Any? =
        when {
            contentType != null && Streams.isMultipart(contentType) -> Multipart.summary(bytes, contentType, truncated = true)
            BodyCapture.isEventStream(contentType) -> SseTap().apply { copy(bytes) }.summary(cut = true)
            else -> null
        }

    private object Json {
        private val mapper = JsonMapper.builder().build()

        fun parse(bytes: ByteArray): Any? = mapper.readValue(bytes, Any::class.java)
    }
}

/** `201 Created`, `402 Payment Required`. */
internal fun statusLabel(code: Int): String =
    CallIds.statusLabel(
        code,
        org.springframework.http.HttpStatus
            .resolve(code)
            ?.reasonPhrase,
    )
