package io.github.lsdconsulting.lsd.mono.jvm.properties

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi

/**
 * Reads a property that an integration module owns, through the same sources as core's own keys
 * (system property, environment variable, JUnit configuration parameters, `lsd-mono.properties`),
 * with the same boolean rules and the same warning for a value that is not a boolean.
 */
@InternalLsdApi
public object LsdLookup {
    /** The value set for [key] in any source, else [default]. */
    @JvmStatic
    public fun lookup(
        key: String,
        default: String?,
    ): String? = LsdConfig.lookup(key) ?: default

    /**
     * [key] read as a boolean: `true`, `yes`, `on` and `1` are true; `false`, `no`, `off` and `0`
     * are false, in any case. Any other value is warned about once and [default] is used.
     */
    @JvmStatic
    public fun boolean(
        key: String,
        default: Boolean,
    ): Boolean {
        val raw = LsdConfig.lookup(key)
        LsdKey.parseBoolean(raw)?.let { return it }
        if (raw != null) {
            LsdConfig.warnOnce(key, raw) {
                "LSD: '$raw' is not a boolean for $key, so the default ($default) is used. " +
                    "Use true/false, yes/no, on/off or 1/0."
            }
        }
        return default
    }
}
