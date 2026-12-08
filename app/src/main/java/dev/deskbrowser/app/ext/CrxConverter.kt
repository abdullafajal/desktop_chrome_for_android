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

    /** What the conversion did, for the UI. */
    data class Result(val geckoId: String, val sidePanel: Boolean, val debugger: Boolean = false)

    /**
     * Rewrites the manifest for Gecko, adds the Chrome compatibility script and
     * writes an installable .xpi.
     * @param id the Chrome Web Store id, used to give the add-on a stable Gecko id.
     */
    fun convert(crx: ByteArray, id: String?, out: File): Result {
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
        val result = patchManifest(manifest, id) { path -> entries[path.trimStart('/')] }
        entries["manifest.json"] = manifest.toString(2).toByteArray(Charsets.UTF_8)

        // The compat script goes into every extension page, first thing in <head>.
        entries[ChromeCompat.FILE] = ChromeCompat.SCRIPT.toByteArray(Charsets.UTF_8)
        for (name in entries.keys.toList()) {
            val lower = name.lowercase()
            if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                entries[name] = injectScript(String(entries.getValue(name), Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
            }
        }

        out.parentFile?.mkdirs()
        ZipOutputStream(out.outputStream().buffered()).use { zout ->
            // manifest first: some installers read it before the rest.
            for (name in listOf("manifest.json") + entries.keys.filter { it != "manifest.json" }) {
                zout.putNextEntry(ZipEntry(name))
                zout.write(entries.getValue(name))
                zout.closeEntry()
            }
        }
        return result
    }

    private val headTag = Regex("<head(\\s[^>]*)?>", RegexOption.IGNORE_CASE)

    internal fun injectScript(html: String): String {
        val tag = "<script src=\"/${ChromeCompat.FILE}\"></script>"
        if (html.contains(ChromeCompat.FILE)) return html
        val head = headTag.find(html)
        return if (head != null) html.substring(0, head.range.last + 1) + tag + html.substring(head.range.last + 1)
        else tag + html
    }

    private val importScriptsCall = Regex("importScripts\\s*\\(([^)]*)\\)")
    private val quoted = Regex("[\"']([^\"']+)[\"']")

    /**
     * @param readFile reads a file of the package (used to find importScripts() in the
     *   service worker, so those scripts load before it as background scripts).
     */
    internal fun patchManifest(
        manifest: JSONObject,
        id: String?,
        readFile: (String) -> ByteArray? = { null },
    ): Result {
        // Gecko needs an explicit id for unsigned (and all MV3) extensions.
        val bss = manifest.optJSONObject("browser_specific_settings") ?: JSONObject()
        val gecko = bss.optJSONObject("gecko") ?: JSONObject()
        if (!gecko.has("id")) gecko.put("id", "${id ?: "crx-" + System.currentTimeMillis()}@chrome-store")
        bss.put("gecko", gecko)
        manifest.put("browser_specific_settings", bss)
        manifest.remove("update_url")
        manifest.remove("key")

        // MV3 service worker -> Gecko background script (same file, same APIs),
        // with the compat script and any importScripts() files loaded first.
        val background = manifest.optJSONObject("background")
        if (background != null && background.has("service_worker") && !background.has("scripts")) {
            val worker = background.getString("service_worker").trimStart('/')
            val scripts = JSONArray().put(ChromeCompat.FILE)
            val isModule = background.optString("type") == "module"
            if (!isModule) {
                readFile(worker)?.let { String(it, Charsets.UTF_8) }?.let { source ->
                    val base = worker.substringBeforeLast('/', "")
                    for (call in importScriptsCall.findAll(source)) {
                        for (q in quoted.findAll(call.groupValues[1])) {
                            val path = q.groupValues[1]
                            if (path.contains("://")) continue
                            val resolved = if (path.startsWith("/") || base.isEmpty()) path.trimStart('/') else "$base/$path"
                            scripts.put(resolved)
                        }
                    }
                }
            }
            scripts.put(worker)
            background.put("scripts", scripts)
            background.remove("service_worker")
        } else if (background != null && background.has("scripts")) {
            val old = background.getJSONArray("scripts")
            val scripts = JSONArray().put(ChromeCompat.FILE)
            for (i in 0 until old.length()) scripts.put(old.get(i))
            background.put("scripts", scripts)
        }

        // Chrome's side panel -> the toolbar button's page (docked on the right in landscape).
        var sidePanel = false
        val panelPath = manifest.optJSONObject("side_panel")?.optString("default_path")?.takeIf { it.isNotBlank() }
        if (panelPath != null) {
            val key = if (manifest.optInt("manifest_version", 2) >= 3) "action" else "browser_action"
            val action = manifest.optJSONObject(key) ?: JSONObject().also { manifest.put(key, it) }
            if (!action.has("default_popup")) {
                action.put("default_popup", panelPath)
                sidePanel = true
            }
        }

        // Chrome-only keys Gecko rejects or ignores loudly.
        for (key in listOf("minimum_chrome_version", "differential_fingerprint", "side_panel", "offline_enabled")) {
            manifest.remove(key)
        }
        val permissions = manifest.optJSONArray("permissions")
        var debugger = false
        if (permissions != null) {
            // "debugger" is provided by our compat layer (see DebuggerBridge), not by Gecko.
            debugger = (0 until permissions.length()).any { permissions.optString(it) == "debugger" }
            val unsupported = setOf("sidePanel", "offscreen", "readingList", "tabGroups", "enterprise.platformKeys", "debugger")
            val kept = JSONArray()
            for (i in 0 until permissions.length()) {
                val p = permissions.optString(i)
                if (p !in unsupported) kept.put(p)
            }
            manifest.put("permissions", kept)
        }
        return Result(gecko.getString("id"), sidePanel, debugger)
    }

    private fun stripBom(s: String) = if (s.startsWith("﻿")) s.substring(1) else s
}
