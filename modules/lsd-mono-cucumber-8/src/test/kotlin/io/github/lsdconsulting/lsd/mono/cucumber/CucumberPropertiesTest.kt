package io.github.lsdconsulting.lsd.mono.cucumber

import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Cucumber plugin's own property: its name is unchanged, and it keeps its default and parsing. */
@LsdTestConfig
class CucumberPropertiesTest {
    @Test
    fun `the key keeps its name`() {
        assertEquals("lsd.mono.cucumber.splitBySteps", CucumberProperties.SPLIT_BY_STEPS)
    }

    @Test
    fun `splitBySteps is off unless turned on`() {
        System.clearProperty(CucumberProperties.SPLIT_BY_STEPS)
        assertFalse(CucumberProperties.splitBySteps())
        try {
            System.setProperty(CucumberProperties.SPLIT_BY_STEPS, "yes")
            assertTrue(CucumberProperties.splitBySteps())
            System.setProperty(CucumberProperties.SPLIT_BY_STEPS, "maybe")
            assertFalse(CucumberProperties.splitBySteps(), "not a boolean: the default")
        } finally {
            System.clearProperty(CucumberProperties.SPLIT_BY_STEPS)
        }
    }
}
