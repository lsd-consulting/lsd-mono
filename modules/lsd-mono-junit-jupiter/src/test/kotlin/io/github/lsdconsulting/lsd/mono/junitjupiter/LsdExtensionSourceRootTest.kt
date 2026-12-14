package io.github.lsdconsulting.lsd.mono.junitjupiter

import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.jvm.testing.ReportJson
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory
import java.io.File
import java.nio.file.Path

/**
 * The extension passes the directories in lsd.mono.junit.sourceRoot to the source lookup, and they are
 * searched before src/test/kotlin. The configured root holds a copy of the fixture's source with a
 * marker line inside the test method that the real file does not have, so the fact shows which file
 * was read.
 */
@LsdTestConfig(deterministicIds = true)
class LsdExtensionSourceRootTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var sourceRoot: File

    @BeforeEach
    fun setUp() {
        LsdContext.instance.clear()
        System.clearProperty(JunitProperties.SOURCE_ROOT)
        val pkg = SourceRootFixture::class.java.packageName.replace('.', '/')
        val real = fixtureSource(pkg)
        val text = real.readText()
        assertEquals(1, text.split(FIXTURE_LINE).size - 1, "fixture line found once")
        File(sourceRoot, "$pkg/SourceRootFixture.kt").apply {
            parentFile.mkdirs()
            writeText(text.replace(FIXTURE_LINE, FIXTURE_LINE + "\n        " + MARKER))
        }
    }

    @AfterEach
    fun restore() {
        System.clearProperty(JunitProperties.SOURCE_ROOT)
        LsdContext.instance.clear()
    }

    /** This file, which declares the fixture, found from the working directory or a parent of it. */
    private fun fixtureSource(pkg: String): File =
        generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .flatMap {
                sequenceOf(
                    File(it, "src/test/kotlin/$pkg/LsdExtensionSourceRootTest.kt"),
                    File(it, "modules/lsd-mono-junit-jupiter/src/test/kotlin/$pkg/LsdExtensionSourceRootTest.kt"),
                )
            }.first { it.isFile }

    private fun sourceFact(): String? {
        val request =
            LauncherDiscoveryRequestBuilder
                .request()
                .selectors(selectClass(SourceRootFixture::class.java))
                .build()
        LauncherFactory.create().execute(request)
        val scenario = ReportJson.single(tempDir, "SourceRootFixture-*-report.json").scenario("source root fixture: runs")
        return scenario.facts.singleOrNull { it.first == "Test source" }?.second
    }

    @Test
    fun `lsd mono junit sourceRoot is searched before the default roots`() {
        System.setProperty(JunitProperties.SOURCE_ROOT, sourceRoot.absolutePath)
        try {
            val source = sourceFact()
            assertTrue(source != null && MARKER in source.lines().map { it.trim() }, "read from the configured root: $source")
        } finally {
            System.clearProperty(JunitProperties.SOURCE_ROOT)
        }
    }

    @Test
    fun `with sourceRoot unset the source comes from src test kotlin`() {
        val source = sourceFact()
        assertEquals(
            listOf("@Test", "fun runs() {", "}"),
            source?.lines()?.filter { it.isNotBlank() }?.let { listOf(it.first(), it[1], it.last()) },
            source,
        )
        assertFalse(MARKER in source.orEmpty(), source)
    }

    private companion object {
        const val MARKER = "// from the configured source root"
        const val FIXTURE_LINE = "        LsdContext.instance.addFact(\"ran\", \"yes\")"
    }
}

/** Its source is src/test/kotlin, a default root. Launched by LsdExtensionSourceRootTest. */
@Tag("lsd-fixture")
@ExtendWith(LsdExtension::class)
class SourceRootFixture {
    @Test
    fun runs() {
        LsdContext.instance.addFact("ran", "yes")
    }
}
