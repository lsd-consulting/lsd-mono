package io.github.lsdconsulting.lsd.mono.junitjupiter

import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdLookup

/**
 * The JUnit extension's own properties. Their names are listed with the other keys in the
 * configuration reference (docs/jvm-api.md).
 */
internal object JunitProperties {
    /**
     * `false` leaves the test method's source out of each JUnit scenario's Key facts. Default
     * `true`; a test whose source is not found just has no source.
     */
    const val SHOW_SOURCE: String = "lsd.mono.junit.showSource"

    /**
     * Comma-separated test source directories the JUnit extension looks in for a test's source
     * before `src/test/kotlin` and `src/test/java`, for example `src/integrationTest/kotlin`.
     */
    const val SOURCE_ROOT: String = "lsd.mono.junit.sourceRoot"

    /** Whether the JUnit extension adds each test method's source ([SHOW_SOURCE]). */
    fun showSource(): Boolean = LsdLookup.boolean(SHOW_SOURCE, default = true)

    /** The [SOURCE_ROOT] directories, trimmed, blanks dropped. */
    fun sourceRoots(): List<String> =
        LsdLookup
            .lookup(SOURCE_ROOT, null)
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
}
