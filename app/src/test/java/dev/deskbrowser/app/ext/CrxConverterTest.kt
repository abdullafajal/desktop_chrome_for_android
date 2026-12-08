package dev.deskbrowser.app.ext

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class CrxConverterTest {

    private fun zip(files: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, body) in files) {
                z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun crx3(zip: ByteArray, headerSize: Int = 7): ByteArray {
        val head = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .put("Cr24".toByteArray()).putInt(3).putInt(headerSize).array()
        return head + ByteArray(headerSize) { 0x55 } + zip
    }

    private fun crx2(zip: ByteArray, keyLen: Int = 5, sigLen: Int = 3): ByteArray {
        val head = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .put("Cr24".toByteArray()).putInt(2).putInt(keyLen).putInt(sigLen).array()
        return head + ByteArray(keyLen + sigLen) { 0x11 } + zip
    }

    @Test
    fun stripsCrx3AndCrx2Headers() {
        val z = zip(mapOf("manifest.json" to "{}"))
        assertArrayEquals(z, CrxConverter.crxToZip(crx3(z)))
        assertArrayEquals(z, CrxConverter.crxToZip(crx2(z)))
        assertArrayEquals(z, CrxConverter.crxToZip(z)) // plain zip passes through
    }

    @Test
    fun convertsMv3ServiceWorkerAndAddsGeckoId() {
        val manifest = """
            {
              "manifest_version": 3,
              "name": "Test",
              "version": "1.0",
              "update_url": "https://clients2.google.com/service/update2/crx",
              "background": { "service_worker": "bg.js", "type": "module" },
              "permissions": ["storage", "sidePanel", "tabs"]
            }
        """.trimIndent()
        val crx = crx3(zip(mapOf("manifest.json" to manifest, "bg.js" to "1;", "_metadata/verified_contents.json" to "[]")))
        val out = File.createTempFile("ext", ".xpi")
        CrxConverter.convert(crx, "abcdefghijklmnopabcdefghijklmnop", out)

        ZipFile(out).use { z ->
            assertTrue(z.getEntry("bg.js") != null)
            assertTrue(z.getEntry("_metadata/verified_contents.json") == null)
            val m = JSONObject(z.getInputStream(z.getEntry("manifest.json")).bufferedReader().readText())
            assertEquals(
                "abcdefghijklmnopabcdefghijklmnop@chrome-store",
                m.getJSONObject("browser_specific_settings").getJSONObject("gecko").getString("id"),
            )
            val bg = m.getJSONObject("background")
            assertEquals(ChromeCompat.FILE, bg.getJSONArray("scripts").getString(0))
            assertEquals("bg.js", bg.getJSONArray("scripts").getString(1))
            assertTrue(z.getEntry(ChromeCompat.FILE) != null)
            assertFalse(bg.has("service_worker"))
            assertEquals("module", bg.getString("type"))
            assertFalse(m.has("update_url"))
            val perms = m.getJSONArray("permissions")
            assertEquals(2, perms.length())
            assertEquals("storage", perms.getString(0))
            assertEquals("tabs", perms.getString(1))
        }
        out.delete()
    }

    @Test
    fun keepsExistingGeckoId() {
        val m = JSONObject("""{"browser_specific_settings":{"gecko":{"id":"me@example.org"}}}""")
        CrxConverter.patchManifest(m, "x")
        assertEquals("me@example.org", m.getJSONObject("browser_specific_settings").getJSONObject("gecko").getString("id"))
    }

    @Test
    fun sidePanelBecomesActionPopupAndPagesGetCompatScript() {
        val manifest = """
            {
              "manifest_version": 3, "name": "Panel", "version": "1",
              "side_panel": { "default_path": "sidepanel.html" },
              "action": { "default_title": "Open" },
              "background": { "service_worker": "sw/main.js" }
            }
        """.trimIndent()
        val sw = "importScripts('lib.js', \"/shared/util.js\");\nchrome.sidePanel.setPanelBehavior({});"
        val html = "<!doctype html><html><HEAD lang=en><title>x</title></HEAD><body><header>h</header></body></html>"
        val crx = crx3(zip(mapOf("manifest.json" to manifest, "sw/main.js" to sw, "sidepanel.html" to html)))
        val out = File.createTempFile("ext", ".xpi")
        val result = CrxConverter.convert(crx, "pppppppppppppppppppppppppppppppp", out)
        assertTrue(result.sidePanel)
        assertEquals("pppppppppppppppppppppppppppppppp@chrome-store", result.geckoId)

        ZipFile(out).use { z ->
            val m = JSONObject(z.getInputStream(z.getEntry("manifest.json")).bufferedReader().readText())
            assertEquals("sidepanel.html", m.getJSONObject("action").getString("default_popup"))
            assertFalse(m.has("side_panel"))
            val scripts = m.getJSONObject("background").getJSONArray("scripts")
            assertEquals(
                listOf(ChromeCompat.FILE, "sw/lib.js", "shared/util.js", "sw/main.js"),
                (0 until scripts.length()).map { scripts.getString(it) },
            )
            val page = z.getInputStream(z.getEntry("sidepanel.html")).bufferedReader().readText()
            assertTrue(page.contains("<HEAD lang=en><script src=\"/${ChromeCompat.FILE}\"></script><title>"))
            assertEquals(1, Regex(ChromeCompat.FILE).findAll(page).count())
        }
        out.delete()
    }

    @Test
    fun existingPopupIsKept() {
        val m = JSONObject("""{"manifest_version":3,"side_panel":{"default_path":"p.html"},"action":{"default_popup":"pop.html"}}""")
        val r = CrxConverter.patchManifest(m, "x")
        assertFalse(r.sidePanel)
        assertEquals("pop.html", m.getJSONObject("action").getString("default_popup"))
    }

    @Test(expected = java.io.IOException::class)
    fun rejectsGarbage() {
        CrxConverter.crxToZip(ByteArray(32) { 7 })
    }
}
