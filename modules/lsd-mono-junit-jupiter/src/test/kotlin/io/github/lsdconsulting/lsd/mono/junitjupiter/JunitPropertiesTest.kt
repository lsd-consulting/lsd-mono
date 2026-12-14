package io.github.lsdconsulting.lsd.mono.junitjupiter

import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The JUnit extension's own properties: their names are unchanged, and they keep their defaults and parsing. */
@LsdTestConfig
class JunitPropertiesTest {
    @Test
    fun `the keys keep their names`() {
        assertEquals("lsd.mono.junit.showSource", JunitProperties.SHOW_SOURCE)
        assertEquals("lsd.mono.junit.sourceRoot", JunitProperties.SOURCE_ROOT)
    }

    @Test
    fun `showSource is on unless turned off`() {
        System.clearProperty(JunitProperties.SHOW_SOURCE)
        assertTrue(JunitProperties.showSource())
        try {
            System.setProperty(JunitProperties.SHOW_SOURCE, "off")
            assertFalse(JunitProperties.showSource())
            System.setProperty(JunitProperties.SHOW_SOURCE, "maybe")
            assertTrue(JunitProperties.showSource(), "not a boolean: the default")
        } finally {
            System.clearProperty(JunitProperties.SHOW_SOURCE)
        }
    }

    @Test
    fun `sourceRoots are split on commas, trimmed, with blanks dropped`() {
        System.clearProperty(JunitProperties.SOURCE_ROOT)
        assertEquals(emptyList<String>(), JunitProperties.sourceRoots())
        try {
            System.setProperty(JunitProperties.SOURCE_ROOT, " src/it/kotlin, ,src/it/java ")
            assertEquals(listOf("src/it/kotlin", "src/it/java"), JunitProperties.sourceRoots())
        } finally {
            System.clearProperty(JunitProperties.SOURCE_ROOT)
        }
    }
}
