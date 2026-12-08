package dev.deskbrowser.app

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.webkit.URLUtil
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.deskbrowser.app.ext.ExtensionManager
import dev.deskbrowser.app.gecko.NavigationAdapter
import dev.deskbrowser.app.gecko.Prompts
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse

/**
 * All browser state: tabs, which one is shown, layout mode, dialogs and extensions.
 * Lives in the Application so it survives the Activity being recreated.
 */
class BrowserState(
    private val context: Context,
    val runtime: GeckoRuntime,
    initialDesktop: Boolean,
) {

    val tabs = mutableStateListOf<Tab>()
    var selectedId by mutableLongStateOf(-1L)
        private set
    val selected: Tab? get() = tabs.firstOrNull { it.id == selectedId }

    /** True in landscape: desktop chrome and desktop sites. */
    var desktopLayout by mutableStateOf(initialDesktop)
        private set
    var fullscreen by mutableStateOf(false)
        private set
    var showTabSwitcher by mutableStateOf(false)
    var showExtensions by mutableStateOf(false)

    val prompts = Prompts(context)
    val extensions = ExtensionManager(context, this)

    /** The on-screen GeckoView, set by the UI; used for thumbnails. */
    var geckoView: GeckoView? = null

    private var nextId = 1L
    private val prefs = context.getSharedPreferences("browser", Context.MODE_PRIVATE)

    init {
        extensions.start()
        restoreTabs()
        if (tabs.isEmpty()) newTab(null)
    }

    // ---------------------------------------------------------------- tabs

    private fun createSession(): GeckoSession {
        val desktop = desktopLayout
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .useTrackingProtection(true)
            .userAgentMode(if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .build()
        return GeckoSession(settings)
    }

    /**
     * Opens a tab. [open] = false returns a tab whose session Gecko itself will open
     * (window.open / extension tabs.create hand us a session to fill).
     */
    fun newTab(url: String?, select: Boolean = true, open: Boolean = true, after: Tab? = null): Tab {
        val session = createSession()
        val tab = Tab(nextId++, session)
        tab.appliedDesktop = desktopLayout
        attachDelegates(tab)
        if (open) {
            session.open(runtime)
            if (url != null && url != Urls.NEW_TAB) {
                tab.url = url
                session.loadUri(url)
            }
        }
        val index = after?.let { tabs.indexOf(it) + 1 }?.takeIf { it > 0 } ?: tabs.size
        tabs.add(index, tab)
        extensions.onTabCreated(tab)
        if (select) select(tab)
        saveTabs()
        return tab
    }

    fun select(tab: Tab) {
        val old = selected
        if (old != null && old !== tab) {
            captureThumbnail(old)
            old.session.setActive(false)
            runtime.webExtensionController.setTabActive(old.session, false)
        }
        selectedId = tab.id
        if (tab.session.isOpen) {
            tab.session.setActive(true)
            runtime.webExtensionController.setTabActive(tab.session, true)
        }
        applyMode(tab)
        tab.pendingUrl?.let { pending ->
            tab.pendingUrl = null
            tab.url = pending
            tab.session.loadUri(pending)
        }
        showTabSwitcher = false
        // A docked side panel stays open across tabs, like Chrome's; popups close.
        if (!(desktopLayout && extensions.popup?.ui?.sidePanel == true)) extensions.closePopup()
    }

    fun closeTab(tab: Tab) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        val wasSelected = tab.id == selectedId
        tabs.removeAt(index)
        if (geckoView?.session === tab.session) geckoView?.releaseSession()
        tab.session.close()
        if (tabs.isEmpty()) {
            newTab(null)
        } else if (wasSelected) {
            select(tabs[(index - 1).coerceAtLeast(0).coerceAtMost(tabs.lastIndex)])
        }
        saveTabs()
    }

    fun tabFor(session: GeckoSession): Tab? = tabs.firstOrNull { it.session === session }

    fun load(input: String, tab: Tab? = selected) {
        val url = Urls.fromInput(input)
        if (tab == null) {
            newTab(url); return
        }
        tab.pendingUrl = null
        if (url == Urls.NEW_TAB) {
            tab.url = ""
            tab.title = ""
        } else {
            tab.url = url
        }
        tab.session.loadUri(url)
    }

    // ---------------------------------------------------------- layout mode

    /** Landscape → desktop chrome + desktop sites; portrait → mobile. Called by the UI. */
    fun setLayout(desktop: Boolean) {
        if (desktopLayout == desktop) return
        desktopLayout = desktop
        extensions.closePopup()
        selected?.let { applyMode(it) }
    }

    fun toggleDesktopSite(tab: Tab) {
        val current = tab.desktopOverride ?: desktopLayout
        tab.desktopOverride = if (!current == desktopLayout) null else !current
        applyMode(tab)
    }

    fun isDesktopSite(tab: Tab) = tab.desktopOverride ?: desktopLayout

    private fun applyMode(tab: Tab) {
        val desktop = isDesktopSite(tab)
        if (tab.appliedDesktop == desktop) return
        tab.appliedDesktop = desktop
        tab.session.settings.userAgentMode =
            if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        tab.session.settings.viewportMode =
            if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        if (tab.session.isOpen && tab.url.isNotBlank() && tab.url != Urls.NEW_TAB && tab.pendingUrl == null) {
            tab.session.reload()
        }
    }

    // ------------------------------------------------------------ helpers

    fun captureThumbnail(tab: Tab) {
        val view = geckoView ?: return
        if (view.session !== tab.session || tab.isNewTabPage) return
        try {
            view.capturePixels().accept({ bmp ->
                if (bmp != null) {
                    val w = 360
                    val h = (bmp.height * w / bmp.width.coerceAtLeast(1)).coerceAtLeast(1)
                    tab.thumbnail = Bitmap.createScaledBitmap(bmp, w, h, true)
                }
            }, { })
        } catch (_: Throwable) {
            // capturePixels throws if the surface is not ready; a missing thumbnail is fine.
        }
    }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    private fun openExternally(uri: String): Boolean {
        return try {
            val intent = if (uri.startsWith("intent:")) Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
            else Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.component = null
            intent.selector = null
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun download(response: WebResponse) {
        val uri = response.uri
        val disposition = response.headers["Content-Disposition"] ?: response.headers["content-disposition"]
        val mime = response.headers["Content-Type"] ?: response.headers["content-type"]
        runCatching { response.body?.close() }
        if (!uri.startsWith("http")) {
            toast("This download can't be saved."); return
        }
        val name = URLUtil.guessFileName(uri, disposition, mime)
        val request = DownloadManager.Request(Uri.parse(uri))
            .setTitle(name)
            .setMimeType(mime?.substringBefore(';'))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        manager.enqueue(request)
        toast("Downloading $name")
    }

    // ----------------------------------------------------------- delegates

    private fun attachDelegates(tab: Tab) {
        val session = tab.session
        session.promptDelegate = prompts.promptDelegate
        session.permissionDelegate = prompts.permissionDelegate

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                tab.loading = true
                tab.progress = 5
                tab.url = url
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                tab.loading = false
                tab.progress = 100
                if (tab.id == selectedId) captureThumbnail(tab)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                tab.progress = progress
            }

            override fun onSecurityChange(
                session: GeckoSession,
                securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
            ) {
                tab.secure = securityInfo.isSecure
            }
        }

        session.navigationDelegate = object : NavigationAdapter() {
            override fun onUrlChanged(session: GeckoSession, url: String?) {
                tab.url = url ?: ""
                saveTabs()
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                tab.canGoBack = canGoBack
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                tab.canGoForward = canGoForward
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                val uri = request.uri
                val lower = uri.lowercase()
                if ((lower.startsWith("https://") || lower.startsWith("http://")) &&
                    lower.substringBefore('?').endsWith(".xpi")
                ) {
                    extensions.installFromUrl(uri)
                    return GeckoResult.deny()
                }
                val scheme = lower.substringBefore(':', "")
                val internal = scheme in setOf(
                    "http", "https", "about", "data", "blob", "file", "moz-extension",
                    "resource", "chrome", "javascript", "view-source", "jar"
                )
                if (!internal) {
                    if (!openExternally(uri)) toast("No app can open this link.")
                    return GeckoResult.deny()
                }
                return GeckoResult.allow()
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val opener = tabFor(session)
                val child = newTab(uri, select = true, open = false, after = opener)
                child.url = uri
                return GeckoResult.fromValue(child.session)
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                tab.title = title ?: ""
                saveTabs()
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                fullscreen = fullScreen
            }

            override fun onCloseRequest(session: GeckoSession) {
                closeTab(tab)
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                val type = (response.headers["Content-Type"] ?: response.headers["content-type"] ?: "").lowercase()
                val path = response.uri.lowercase().substringBefore('?')
                when {
                    type.startsWith("application/x-xpinstall") || path.endsWith(".xpi") -> {
                        runCatching { response.body?.close() }
                        extensions.installFromUrl(response.uri)
                    }
                    type.startsWith("application/x-chrome-extension") || path.endsWith(".crx") -> {
                        runCatching { response.body?.close() }
                        extensions.installCrxFromUrl(response.uri, null)
                    }
                    else -> download(response)
                }
            }

            override fun onCrash(session: GeckoSession) {
                toast("This tab crashed. Reloading.")
                if (!session.isOpen) session.open(runtime)
                session.reload()
            }

            override fun onKill(session: GeckoSession) {
                if (!session.isOpen) session.open(runtime)
                tab.url.takeIf { it.isNotBlank() }?.let { session.loadUri(it) }
            }
        }
    }

    // -------------------------------------------------------- persistence

    private fun saveTabs() {
        val array = JSONArray()
        for (t in tabs) {
            val url = t.pendingUrl ?: t.url
            if (url.isBlank() || url == Urls.NEW_TAB || url.startsWith("moz-extension:")) continue
            array.put(JSONObject().put("url", url).put("title", t.title).put("selected", t.id == selectedId))
        }
        prefs.edit().putString("tabs", array.toString()).apply()
    }

    private fun restoreTabs() {
        val saved = prefs.getString("tabs", null) ?: return
        val array = runCatching { JSONArray(saved) }.getOrNull() ?: return
        var toSelect: Tab? = null
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            val tab = newTab(null, select = false)
            tab.pendingUrl = o.optString("url")
            tab.title = o.optString("title")
            if (o.optBoolean("selected")) toSelect = tab
        }
        (toSelect ?: tabs.lastOrNull())?.let { select(it) }
    }
}
