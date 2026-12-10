package top.pietrasik.portcullis.core.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

// Proves JVM unit tests run in a library module under AGP 9 built-in Kotlin.
class ScaffoldTest {

    @Test
    fun `library module compiles and its unit tests run`() {
        assertEquals("core-network", Scaffold.MODULE)
    }
}
