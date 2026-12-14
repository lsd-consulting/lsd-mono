package io.github.lsdconsulting.lsd.mono.jvm.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readLines

/**
 * The dependency rule for `jvm.domain` (the innermost package): its sources, in sub-directories too, import only the JDK and the Kotlin
 * standard library, and name no other lsd-mono package in code. Everything else depends on the domain, never the
 * reverse. A source scan, so a stray import fails here before it shows up as a package cycle.
 */
class DomainDependencyDirectionTest {
    private val domain: Path =
        Path.of("src/main/kotlin/io/github/lsdconsulting/lsd/mono/jvm/domain").toAbsolutePath().normalize()

    private val sources: List<Path> by lazy {
        Files.walk(domain).use { files -> files.filter { it.isRegularFile() && it.extension == "kt" }.sorted().toList() }
    }

    @Test
    fun `the domain sources are found`() {
        assertTrue(sources.isNotEmpty(), "no domain sources under $domain")
        assertTrue(sources.any { it.name == "Scenario.kt" }, "found ${sources.map { it.name }}")
    }

    @Test
    fun `the domain imports only the JDK and the Kotlin standard library`() {
        val outward = sources.flatMap { file ->
            file
                .readLines()
                .filter { it.startsWith("import ") }
                .map { it.removePrefix("import ").trim() }
                .filterNot { it.startsWith("java.") || it.startsWith("kotlin.") }
                .map { "${file.name}: $it" }
        }
        assertEquals(emptyList<String>(), outward)
    }

    @Test
    fun `the domain names no lsd-mono package outside itself in code`() {
        val outward = sources.flatMap { file ->
            file
                .readLines()
                .filterNot { it.trimStart().let { line -> line.startsWith("*") || line.startsWith("/*") || line.startsWith("//") } }
                .filterNot { it.startsWith("package ") }
                .filter { it.contains("io.github.lsdconsulting") && !it.contains("io.github.lsdconsulting.lsd.mono.jvm.domain") }
                .map { "${file.name}: ${it.trim()}" }
        }
        assertEquals(emptyList<String>(), outward)
    }
}
