package io.nanokernel.bridge

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** NFR-BRG-02: bridge, core, security and sample host main sources must never use reflection. */
class ZeroReflectionTest {

    private val banned = listOf(
        "java.lang.reflect",
        "kotlin.reflect",
        "Class.forName",
        "::class.java.getMethod",
        "getDeclaredMethod",
        ".invoke("
    )

    @Test
    fun `main sources contain no reflection`() {
        // Tests run from the module dir; sibling modules are one level up.
        val roots = listOf("src/main", "../nanokernel-core/src/main", "../nanokernel-security/src/main", "../app/src/main")
        roots.forEach { assertTrue("missing $it from ${File(".").absolutePath}", File(it).isDirectory) }
        val sources = roots.flatMap { root ->
            File(root).walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
        }
        assertTrue("no sources found from ${File(".").absolutePath}", sources.isNotEmpty())

        val hits = sources.flatMap { file ->
            val text = file.readText()
            banned.filter { it in text }.map { "${file.path}: $it" }
        }
        assertTrue("reflection usage found: $hits", hits.isEmpty())
    }
}
