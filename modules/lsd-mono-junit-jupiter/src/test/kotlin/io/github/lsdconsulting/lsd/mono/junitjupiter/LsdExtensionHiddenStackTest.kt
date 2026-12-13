package io.github.lsdconsulting.lsd.mono.junitjupiter

import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.jvm.testing.ReportJson
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory
import org.opentest4j.TestAbortedException
import java.nio.file.Path
import java.util.stream.Stream

/**
 * With lsd.mono.hideStacktrace=true, a failed or aborted test's error leaves its stack out, on every path
 * that completes it: the watcher (testFailed, testAborted) and the dynamic-test invocation.
 */
@LsdTestConfig(deterministicIds = true)
class LsdExtensionHiddenStackTest {
    @TempDir
    lateinit var tempDir: Path

    @BeforeEach
    fun setUp() {
        LsdContext.instance.clear()
        System.setProperty(LsdProperties.HIDE_STACKTRACE, "true")
    }

    @AfterEach
    fun restore() {
        System.clearProperty(LsdProperties.HIDE_STACKTRACE)
        LsdContext.instance.clear()
    }

    private fun execute(klass: Class<*>) {
        val request =
            LauncherDiscoveryRequestBuilder
                .request()
                .selectors(selectClass(klass))
                .build()
        LauncherFactory.create().execute(request)
    }

    private fun reportJson(className: String): ReportJson = ReportJson.single(tempDir, "$className-*-report.json")

    @Test
    fun `a failed and an aborted test leave the stack out`() {
        execute(HiddenStackOutcomeFixture::class.java)

        val report = reportJson("HiddenStackOutcomeFixture")
        val failed = report.scenario("hidden stack outcome fixture: fails")
        assertEquals("error", failed.status, failed.json)
        assertEquals(HIDDEN, failed.error?.get("stack"), failed.json)
        val aborted = report.scenario("hidden stack outcome fixture: aborts")
        assertEquals("aborted", aborted.status, aborted.json)
        assertEquals(HIDDEN, aborted.error?.get("stack"), aborted.json)
    }

    @Test
    fun `a failed and an aborted dynamic test leave the stack out`() {
        execute(HiddenStackDynamicFixture::class.java)

        val report = reportJson("HiddenStackDynamicFixture")
        val failed = report.scenario("hidden stack dynamic fixture: cases: child fails")
        assertEquals("error", failed.status, failed.json)
        assertEquals(HIDDEN, failed.error?.get("stack"), failed.json)
        val aborted = report.scenario("hidden stack dynamic fixture: cases: child aborts")
        assertEquals("aborted", aborted.status, aborted.json)
        assertEquals(HIDDEN, aborted.error?.get("stack"), aborted.json)
    }

    private companion object {
        const val HIDDEN = "[Displaying the stacktrace was disabled or no cause was provided]"
    }
}

@Tag("lsd-fixture")
@ExtendWith(LsdExtension::class)
class HiddenStackOutcomeFixture {
    @Test
    fun fails(): Unit = throw IllegalStateException("boom")

    @Test
    fun aborts(): Unit = throw TestAbortedException("stopped early")
}

@Tag("lsd-fixture")
@ExtendWith(LsdExtension::class)
class HiddenStackDynamicFixture {
    @TestFactory
    fun cases(): Stream<DynamicTest> =
        Stream.of(
            DynamicTest.dynamicTest("child fails") { throw IllegalStateException("boom") },
            DynamicTest.dynamicTest("child aborts") { throw TestAbortedException("stopped early") },
        )
}
