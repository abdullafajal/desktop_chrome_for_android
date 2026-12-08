package dev.deskbrowser.app.ext

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Turns a Chrome extension package (.crx, CRX2 or CRX3) into a WebExtension zip
 * Gecko can install. The extension's own code is not changed: Gecko already
 * understands the `chrome.*` namespace. Only the manifest gets what Gecko needs.
 */
object CrxConverter {

    /** Strips the CRX header and returns the plain zip bytes. Plain zips pass through. */
    fun crxToZip(bytes: ByteArray): ByteArray {
        if (bytes.size < 16) throw IOException("File is too small to be an extension")
        val magic = String(bytes, 0, 4, Charsets.US_ASCII)
        if (magic != "Cr24") {
            if (bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) return bytes
            throw IOException("Not a Chrome extension package")
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val version = buf.getInt(4)
        val zipStart = when (version) {
            3 -> 12 + buf.getInt(8)
            2 -> 16 + buf.getInt(8) + buf.getInt(12)
            else -> throw IOException("Unsupported CRX version $version")
        }
        if (zipStart <= 0 || zipStart >= bytes.size) throw IOException("Broken CRX header")
        return bytes.copyOfRange(zipStart, bytes.size)
    }

    /**
     * Rewrites the manifest for Gecko and writes an installable .xpi.
     * @param id the Chrome Web Store id, used to give the add-on a stable Gecko id.
     */
    fun convert(crx: ByteArray, id: String?, out: File) {
        val zip = crxToZip(crx)
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                if (e.isDirectory) continue
                val name = e.name.trimStart('/')
                if (name.startsWith("_metadata/") || name.startsWith("META-INF/")) continue
                val bytes = ByteArrayOutputStream().also { zin.copyTo(it) }.toByteArray()
                entries[name] = bytes
            }
        }
        val manifestBytes = entries["manifest.json"] ?: throw IOException("manifest.json is missing")
        val manifest = JSONObject(stripBom(String(manifestBytes, Charsets.UTF_8)))
        patchManifest(manifest, id)
        entries["manifest.json"] = manifest.toString(2).toByteArray(Charsets.UTF_8)

        out.parentFile?.mkdirs()
        ZipOutputStream(out.outputStream().buffered()).use { zout ->
            // manifest first: some installers read it before the rest.
            for (name in listOf("manifest.json") + entries.keys.filter { it != "manifest.json" }) {
                zout.putNextEntry(ZipEntry(name))
                zout.write(entries.getValue(name))
                zout.closeEntry()
            }
        }
    }

    internal fun patchManifest(manifest: JSONObject, id: String?) {
        // Gecko needs an explicit id for unsigned (and all MV3) extensions.
        val bss = manifest.optJSONObject("browser_specific_settings") ?: JSONObject()
        val gecko = bss.optJSONObject("gecko") ?: JSONObject()
        if (!gecko.has("id")) gecko.put("id", "${id ?: "crx-" + System.currentTimeMillis()}@chrome-store")
        bss.put("gecko", gecko)
        manifest.put("browser_specific_settings", bss)
        manifest.remove("update_url")
        manifest.remove("key")

        // MV3 service worker → Gecko event page (same script; Gecko gives it the same APIs).
        val background = manifest.optJSONObject("background")
        if (background != null && background.has("service_worker") && !background.has("scripts")) {
            background.put("scripts", JSONArray().put(background.getString("service_worker")))
            background.remove("service_worker")
        }

        // Chrome-only keys Gecko rejects or ignores loudly.
        for (key in listOf("minimum_chrome_version", "differential_fingerprint", "side_panel", "offline_enabled")) {
            manifest.remove(key)
        }
        val permissions = manifest.optJSONArray("permissions")
        if (permissions != null) {
            val unsupported = setOf("sidePanel", "offscreen", "readingList", "tabGroups", "enterprise.platformKeys")
            val kept = JSONArray()
            for (i in 0 until permissions.length()) {
                val p = permissions.optString(i)
                if (p !in unsupported) kept.put(p)
            }
            manifest.put("permissions", kept)
        }
    }

    private fun stripBom(s: String) = if (s.startsWith("﻿")) s.substring(1) else s
}
