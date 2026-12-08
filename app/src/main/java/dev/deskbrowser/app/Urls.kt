package dev.deskbrowser.app

import android.net.Uri

object Urls {
    const val NEW_TAB = "about:blank"
    const val ADDONS = "https://addons.mozilla.org/firefox/extensions/"
    const val CHROME_STORE = "https://chromewebstore.google.com/"

    private val knownSchemes = listOf(
        "http:", "https:", "about:", "file:", "data:", "blob:", "moz-extension:",
        "view-source:", "javascript:", "resource:"
    )

    /** Turns what was typed in the address bar into a URL (or a search). */
    fun fromInput(input: String): String {
        val text = input.trim()
        if (text.isEmpty()) return NEW_TAB
        val lower = text.lowercase()
        if (knownSchemes.any { lower.startsWith(it) }) return text
        val looksLikeHost = !text.contains(' ') && (
            text.contains('.') || lower.startsWith("localhost") ||
                Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/.*)?$").matches(text)
            )
        if (looksLikeHost) {
            val http = lower.startsWith("localhost") || lower.matches(Regex("^\\d.*"))
            return (if (http) "http://" else "https://") + text
        }
        return "https://www.google.com/search?q=" + Uri.encode(text)
    }

    /** What the address bar shows when it is not being edited. */
    fun display(url: String): String {
        if (url.isBlank() || url == NEW_TAB) return ""
        return url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
            .removeSuffix("/")
    }

    fun host(url: String): String = runCatching { Uri.parse(url).host ?: "" }.getOrDefault("")

    private val crxId = Regex("^https://chromewebstore\\.google\\.com/detail/(?:[^/]+/)?([a-p]{32})")
    private val crxIdOld = Regex("^https://chrome\\.google\\.com/webstore/detail/(?:[^/]+/)?([a-p]{32})")

    /** The extension id when the URL is a Chrome Web Store detail page. */
    fun chromeStoreId(url: String): String? =
        (crxId.find(url) ?: crxIdOld.find(url))?.groupValues?.get(1)
}
