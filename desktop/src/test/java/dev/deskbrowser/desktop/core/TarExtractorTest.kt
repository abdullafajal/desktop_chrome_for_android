package dev.deskbrowser.desktop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.GZIPInputStream

class TarExtractorTest {

    private fun tar(vararg args: String) {
        val p = ProcessBuilder(listOf("tar") + args).inheritIO().start()
        assertEquals(0, p.waitFor())
    }

    @Test
    fun unpacksFilesLinksAndModes() {
        val src = Files.createTempDirectory("src").toFile()
        val long = "x".repeat(150)
        File(src, "a/b").mkdirs()
        File(src, "a/b/$long.txt").writeText("hello")
        File(src, "bin").mkdirs()
        File(src, "bin/run").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        Files.createSymbolicLink(File(src, "a/link").toPath(), Paths.get("b/$long.txt"))
        Files.createLink(File(src, "bin/hard").toPath(), File(src, "bin/run").toPath())

        for (format in listOf("gnu", "pax")) {
            val archive = File.createTempFile("test", ".tgz")
            tar("--format=$format", "-czf", archive.path, "-C", src.path, ".")
            val out = Files.createTempDirectory("out").toFile()
            GZIPInputStream(archive.inputStream()).use { TarExtractor(out).extract(it) }
            assertEquals("hello", File(out, "a/b/$long.txt").readText())
            assertTrue(Files.isSymbolicLink(File(out, "a/link").toPath()))
            assertEquals("hello", File(out, "a/link").readText())
            assertTrue(File(out, "bin/run").canExecute())
            assertEquals("#!/bin/sh\n", File(out, "bin/hard").readText())
        }
    }

    @Test
    fun staysInsideTarget() {
        val src = Files.createTempDirectory("evil").toFile()
        File(src, "evil.txt").writeText("x")
        val archive = File.createTempFile("test", ".tar")
        tar("-cf", archive.path, "-C", src.path, "--transform", "s,^,../../,", "evil.txt")
        val out = Files.createTempDirectory("out").toFile()
        archive.inputStream().use { TarExtractor(out).extract(it) }
        assertFalse(File(out.parentFile.parentFile, "evil.txt").exists())
    }
}
