package dev.deskbrowser.app.ext

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.deskbrowser.app.BrowserState
import dev.deskbrowser.app.BuildConfig
import dev.deskbrowser.app.Tab
import dev.deskbrowser.app.gecko.DialogRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Proxy
import java.net.HttpURLConnection
import java.net.URL

/** One installed extension as the UI sees it. */
class ExtensionUi(extension: WebExtension) {
    var extension by mutableStateOf(extension)
    val id: String get() = extension.id

    /** Default toolbar action (null when the extension has none). */
    var action by mutableStateOf<WebExtension.Action?>(null)

    /** Per-tab overrides (badge/icon/title set with tabId). */
    val tabActions = mutableStateMapOf<GeckoSession, WebExtension.Action>()
    var pinned by mutableStateOf(true)

    /** A Chrome side-panel extension: its page docks on the right in landscape. */
    var sidePanel by mutableStateOf(false)

    val name: String get() = extension.metaData.name ?: extension.id
    val enabled: Boolean get() = extension.metaData.enabled

    fun actionFor(session: GeckoSession?): WebExtension.Action? {
        val default = action ?: return null
        val override = session?.let { tabActions[it] } ?: return default
        return override.withDefault(default)
    }
}

/** An open extension popup (browser action popup). */
class ExtensionPopup(val ui: ExtensionUi, val session: GeckoSession)

/**
 * Real WebExtension support on top of Gecko's add-on manager: install (signed XPI,
 * or converted CRX on the nightly build), enable/disable/remove, toolbar actions
 * with badges, popups, options pages, and the tabs API (create/update/remove).
 */
class ExtensionManager(private val context: Context, private val browser: BrowserState) {

    val installed = mutableStateListOf<ExtensionUi>()
    var popup by mutableStateOf<ExtensionPopup?>(null)
        private set

    /** Busy text shown while downloading/installing. */
    var busy by mutableStateOf<String?>(null)
        private set

    private val controller: WebExtensionController get() = browser.runtime.webExtensionController
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pinPrefs = context.getSharedPreferences("extension_pins", Context.MODE_PRIVATE)

    fun start() {
        controller.setPromptDelegate(installPromptDelegate())
        controller.setAddonManagerDelegate(object : WebExtensionController.AddonManagerDelegate {
            override fun onInstalled(extension: WebExtension) = register(extension)
            override fun onEnabled(extension: WebExtension) = register(extension)
            override fun onDisabled(extension: WebExtension) = register(extension)
            override fun onUninstalled(extension: WebExtension) {
                installed.removeAll { it.id == extension.id }
                if (popup?.ui?.id == extension.id) closePopup()
            }
        })
        controller.list().accept({ list -> list?.forEach { register(it) } }, { })
        startBridge()
    }

    fun find(id: String) = installed.firstOrNull { it.id == id }

    /** Built-in helper that carries chrome.debugger work from extensions to [DebuggerBridge]. */
    private fun startBridge() {
        val bridge = DebuggerBridge(browser) { id -> pinPrefs.getBoolean("debugger:$id", false) }
        controller.ensureBuiltIn("resource://android/assets/bridge/", BRIDGE_ID).accept({ ext ->
            ext?.setMessageDelegate(bridge, "deskbrowser")
        }, { e -> android.util.Log.w("DesktopBrowser", "Bridge extension failed to load", e) })
    }

    private fun register(extension: WebExtension) {
        if (extension.isBuiltIn) return
        val ui = find(extension.id)?.also { it.extension = extension }
            ?: ExtensionUi(extension).also {
                it.pinned = pinPrefs.getBoolean(extension.id, true)
                it.sidePanel = pinPrefs.getBoolean("sidepanel:" + extension.id, false)
                installed.add(it)
            }
        val actionDelegate = actionDelegate(ui)
        extension.setActionDelegate(actionDelegate)
        extension.setTabDelegate(tabDelegate)
        for (tab in browser.tabs) attachToSession(extension, tab.session, actionDelegate)
    }

    /** New tabs need the per-tab delegates of every extension. */
    fun onTabCreated(tab: Tab) {
        for (ui in installed) attachToSession(ui.extension, tab.session, actionDelegate(ui))
    }

    private fun attachToSession(extension: WebExtension, session: GeckoSession, delegate: WebExtension.ActionDelegate) {
        session.webExtensionController.setActionDelegate(extension, delegate)
        session.webExtensionController.setTabDelegate(extension, sessionTabDelegate)
    }

    fun setPinned(ui: ExtensionUi, pinned: Boolean) {
        ui.pinned = pinned
        pinPrefs.edit().putBoolean(ui.id, pinned).apply()
    }

    // ------------------------------------------------------------ actions

    /** Toolbar click: Gecko either fires browserAction.onClicked or asks us for a popup. */
    fun click(ui: ExtensionUi) {
        val session = browser.selected?.session
        val action = ui.actionFor(session)
        if (action == null) {
            openOptions(ui); return
        }
        if (popup?.ui?.id == ui.id) {
            closePopup(); return
        }
        action.click()
    }

    fun closePopup() {
        val open = popup ?: return
        popup = null
        open.session.close()
    }

    private fun openPopup(ui: ExtensionUi): GeckoResult<GeckoSession> {
        closePopup()
        val session = GeckoSession()
        session.promptDelegate = browser.prompts.promptDelegate
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) {
                if (popup?.session === session) closePopup()
            }
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            // Links with target=_blank in a popup open as normal tabs.
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                closePopup()
                val tab = browser.newTab(uri, select = true, open = false)
                tab.url = uri
                return GeckoResult.fromValue(tab.session)
            }
        }
        session.open(browser.runtime)
        popup = ExtensionPopup(ui, session)
        return GeckoResult.fromValue(session)
    }

    private fun actionDelegate(ui: ExtensionUi) = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            if (session == null) ui.action = action else ui.tabActions[session] = action
        }

        override fun onPageAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            // Page actions show in the same place as browser actions, like Chrome does.
            if (ui.action == null && session == null) ui.action = action
            if (session != null) ui.tabActions[session] = action
        }

        override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? {
            if (popup?.ui?.id == ui.id) {
                closePopup(); return null
            }
            return openPopup(ui)
        }

        override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? =
            openPopup(ui)
    }

    // --------------------------------------------------------------- tabs API

    private val tabDelegate = object : WebExtension.TabDelegate {
        override fun onNewTab(source: WebExtension, createDetails: WebExtension.CreateTabDetails): GeckoResult<GeckoSession>? {
            closePopup()
            val tab = browser.newTab(null, select = createDetails.active != false, open = false)
            tab.url = createDetails.url ?: ""
            return GeckoResult.fromValue(tab.session)
        }

        override fun onOpenOptionsPage(source: WebExtension) {
            find(source.id)?.let { openOptions(it) }
        }
    }

    private val sessionTabDelegate = object : WebExtension.SessionTabDelegate {
        override fun onCloseTab(source: WebExtension?, session: GeckoSession): GeckoResult<AllowOrDeny> {
            val tab = browser.tabFor(session) ?: return GeckoResult.deny()
            browser.closeTab(tab)
            return GeckoResult.allow()
        }

        override fun onUpdateTab(
            extension: WebExtension,
            session: GeckoSession,
            details: WebExtension.UpdateTabDetails,
        ): GeckoResult<AllowOrDeny> {
            val tab = browser.tabFor(session) ?: return GeckoResult.deny()
            if (details.active == true) browser.select(tab)
            return GeckoResult.allow()
        }
    }

    fun openOptions(ui: ExtensionUi) {
        closePopup()
        browser.showExtensions = false
        val url = ui.extension.metaData.optionsPageUrl
        if (url.isNullOrBlank()) {
            browser.toast("${ui.name} has no options page.")
            return
        }
        browser.newTab(url)
    }

    // ------------------------------------------------------------- manage

    fun setEnabled(ui: ExtensionUi, enabled: Boolean) {
        val result = if (enabled) controller.enable(ui.extension, WebExtensionController.EnableSource.USER)
        else controller.disable(ui.extension, WebExtensionController.EnableSource.USER)
        result.accept({ ext -> ext?.let { register(it) } }, { e -> browser.toast("Couldn't change ${ui.name}: ${e?.message}") })
    }

    fun uninstall(ui: ExtensionUi) {
        if (popup?.ui?.id == ui.id) closePopup()
        controller.uninstall(ui.extension).accept({
            installed.removeAll { it.id == ui.id }
        }, { e -> browser.toast("Couldn't remove ${ui.name}: ${e?.message}") })
    }

    // ------------------------------------------------------------- install

    /** Installs a WebExtension (.xpi/.zip) by URL. Gecko checks the signature and asks for permissions. */
    fun installFromUrl(url: String) {
        busy = "Installing extension…"
        geckoInstall(url).accept({ ext ->
            busy = null
            ext?.let {
                register(it)
                browser.toast("${it.metaData.name ?: "Extension"} added")
            }
        }, { e ->
            busy = null
            browser.toast(installError(e))
        })
    }

    /** install(uri) became install(uri, installationMethod) in newer GeckoView; use whichever exists. */
    @Suppress("UNCHECKED_CAST")
    private fun geckoInstall(url: String): GeckoResult<WebExtension> {
        val c = controller
        val withMethod = c.javaClass.methods.firstOrNull {
            it.name == "install" && it.parameterTypes.contentEquals(arrayOf(String::class.java, String::class.java))
        }
        val result = if (withMethod != null) withMethod.invoke(c, url, null)
        else c.javaClass.getMethod("install", String::class.java).invoke(c, url)
        return result as GeckoResult<WebExtension>
    }

    /** Installs a local .xpi, .zip or .crx picked by the user. */
    fun installFromFile(uri: Uri) {
        busy = "Reading extension…"
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("Can't read the file")
                    val out = File(context.filesDir, "extensions/local-${System.currentTimeMillis()}.xpi")
                    val isCrx = bytes.size > 4 && String(bytes, 0, 4, Charsets.US_ASCII) == "Cr24"
                    if (isCrx) rememberConversion(CrxConverter.convert(bytes, null, out)) else {
                        out.parentFile?.mkdirs(); out.writeBytes(bytes)
                    }
                    out
                }
            }
            result.onSuccess { installFromUrl(Uri.fromFile(it).toString()) }
                .onFailure { busy = null; browser.toast("Couldn't install: ${it.message}") }
        }
    }

    private fun rememberConversion(result: CrxConverter.Result) {
        pinPrefs.edit()
            .putBoolean("sidepanel:" + result.geckoId, result.sidePanel)
            .putBoolean("debugger:" + result.geckoId, result.debugger)
            .apply()
        scope.launch { find(result.geckoId)?.sidePanel = result.sidePanel }
    }

    /** Downloads a Chrome extension from the Chrome Web Store and installs it. */
    fun installFromChromeStore(id: String) {
        val url = "https://clients2.google.com/service/update2/crx?response=redirect" +
            "&prodversion=131.0.0.0&acceptformat=crx2,crx3" +
            "&x=id%3D$id%26installsource%3Dondemand%26uc"
        installCrxFromUrl(url, id)
    }

    fun installCrxFromUrl(url: String, id: String?) {
        if (!BuildConfig.UNSIGNED_EXTENSIONS) {
            browser.prompts.show(
                DialogRequest.Confirm(
                    "Chrome extensions need the Nightly app",
                    "This app only installs extensions signed by Mozilla (addons.mozilla.org). " +
                        "The Nightly app installs extensions straight from the Chrome Web Store, " +
                        "and installs next to this one.",
                    positive = "Download Nightly",
                    negative = "Not now",
                ) { download -> if (download) browser.newTab(NIGHTLY_APK) }
            )
            return
        }
        busy = "Downloading extension…"
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = download(url)
                    val out = File(context.filesDir, "extensions/${id ?: "crx-" + System.currentTimeMillis()}.xpi")
                    rememberConversion(CrxConverter.convert(bytes, id, out))
                    out
                }
            }
            result.onSuccess { installFromUrl(Uri.fromFile(it).toString()) }
                .onFailure { busy = null; browser.toast("Couldn't get the extension: ${it.message}") }
        }
    }

    private fun download(url: String): ByteArray {
        var current = URL(url)
        repeat(6) {
            val conn = current.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location") ?: error("Redirect without a location")
                current = URL(current, location)
                conn.disconnect()
                return@repeat
            }
            if (code != 200) error("The store answered $code")
            return conn.inputStream.use { it.readBytes() }
        }
        error("Too many redirects")
    }

    private fun installError(e: Throwable?): String {
        val ie = e as? WebExtension.InstallException
        return when (ie?.code) {
            WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED -> "Install cancelled"
            WebExtension.InstallException.ErrorCodes.ERROR_SIGNEDSTATE_REQUIRED ->
                "This extension isn't signed by Mozilla. Use the Nightly build for unsigned extensions."
            WebExtension.InstallException.ErrorCodes.ERROR_CORRUPT_FILE -> "The extension file is damaged."
            WebExtension.InstallException.ErrorCodes.ERROR_NETWORK_FAILURE -> "Network error while installing."
            WebExtension.InstallException.ErrorCodes.ERROR_INCOMPATIBLE -> "This extension doesn't work in this browser."
            else -> "Couldn't install: ${e?.message ?: "unknown error"}"
        }
    }

    /**
     * Gecko's install/update/optional-permission prompts. Their exact method signatures
     * change between GeckoView versions (onInstallPrompt → onInstallPromptRequest, new
     * response fields), so this is a dynamic proxy: any method whose name ends in
     * "Prompt"/"PromptRequest" shows our dialog and answers with the right type.
     */
    private fun installPromptDelegate(): WebExtensionController.PromptDelegate {
        val iface = WebExtensionController.PromptDelegate::class.java
        return Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "InstallPromptDelegate"
                else -> {
                    if (!method.name.startsWith("on") || !GeckoResult::class.java.isAssignableFrom(method.returnType)) {
                        null
                    } else {
                        val ext = args?.firstOrNull { it is WebExtension } as WebExtension?
                        val perms = args.orEmpty().flatMap { a ->
                            when (a) {
                                is Array<*> -> a.filterIsInstance<String>()
                                is Collection<*> -> a.filterIsInstance<String>()
                                else -> emptyList()
                            }
                        }
                        val result = GeckoResult<Any?>()
                        browser.prompts.show(
                            DialogRequest.Install(
                                name = ext?.metaData?.name ?: "this extension",
                                permissions = perms.map(::describePermission).distinct(),
                                isUpdate = method.name.contains("Update"),
                            ) { allow -> result.complete(promptAnswer(method, allow)) }
                        )
                        result
                    }
                }
            }
        } as WebExtensionController.PromptDelegate
    }

    private fun promptAnswer(method: java.lang.reflect.Method, allow: Boolean): Any? {
        val type = (method.genericReturnType as? ParameterizedType)?.actualTypeArguments?.firstOrNull() as? Class<*>
        if (type == null || type == AllowOrDeny::class.java) return if (allow) AllowOrDeny.ALLOW else AllowOrDeny.DENY
        // e.g. PermissionPromptResponse(isPermissionsGranted, isPrivateModeGranted, …)
        val ctor = type.constructors
            .filter { c -> c.parameterTypes.all { it == java.lang.Boolean::class.java || it == java.lang.Boolean.TYPE } }
            .maxByOrNull { it.parameterCount }
            ?: return null
        val values = Array<Any?>(ctor.parameterCount) { i -> if (i == 0) allow else false }
        return ctor.newInstance(*values)
    }

    private fun describePermission(p: String): String = when {
        p == "<all_urls>" || p == "*://*/*" || p == "http://*/*" || p == "https://*/*" ->
            "Read and change your data on all websites"
        p.contains("://") -> "Read and change your data on ${p.substringAfter("://").substringBefore('/')}"
        p == "tabs" -> "Access browser tabs"
        p == "history" -> "Access browsing history"
        p == "bookmarks" -> "Read and change bookmarks"
        p == "downloads" -> "Download files and read the download history"
        p == "cookies" -> "Read and change cookies"
        p == "storage" || p == "unlimitedStorage" -> "Store data"
        p == "webRequest" || p == "webRequestBlocking" || p.startsWith("declarativeNetRequest") ->
            "Block and change network requests"
        p == "notifications" -> "Show notifications"
        p == "clipboardRead" -> "Read the clipboard"
        p == "clipboardWrite" -> "Write to the clipboard"
        p == "geolocation" -> "Know your location"
        else -> p
    }

    companion object {
        const val BRIDGE_ID = "bridge@deskbrowser.app"

        const val NIGHTLY_APK =
            "https://github.com/abdullafajal/desktop_chrome_for_android/releases/latest/download/desktop-browser-nightly-arm64-v8a.apk"
    }
}
