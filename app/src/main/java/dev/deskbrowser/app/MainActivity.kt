package dev.deskbrowser.app

import android.app.SearchManager
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import dev.deskbrowser.app.gecko.ActivityBridge
import dev.deskbrowser.app.ui.BrowserScreen
import dev.deskbrowser.app.ui.BrowserTheme

class MainActivity : ComponentActivity(), ActivityBridge {

    private val app get() = application as BrowserApp

    private var fileResult: ((List<Uri>) -> Unit)? = null
    private var permissionResult: ((Boolean) -> Unit)? = null

    private val pickOne = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        fileResult?.invoke(listOfNotNull(uri)); fileResult = null
    }
    private val pickMany = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        fileResult?.invoke(uris); fileResult = null
    }
    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { map ->
        permissionResult?.invoke(map.isNotEmpty() && map.values.all { it }); permissionResult = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        app.initialDesktop = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val browser = app.browser
        browser.prompts.bridge = this
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            BrowserTheme {
                BrowserScreen(browser, this)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        if (app.browser.prompts.bridge === this) app.browser.prompts.bridge = null
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val browser = app.browser
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { browser.newTab(it) }
            Intent.ACTION_WEB_SEARCH -> intent.getStringExtra(SearchManager.QUERY)?.let {
                browser.newTab(Urls.fromInput(it))
            }
        }
    }

    override fun pickFiles(mimeTypes: Array<String>, multiple: Boolean, result: (List<Uri>) -> Unit) {
        fileResult?.invoke(emptyList())
        fileResult = result
        if (multiple) pickMany.launch(mimeTypes) else pickOne.launch(mimeTypes)
    }

    override fun requestAndroidPermissions(permissions: Array<String>, result: (Boolean) -> Unit) {
        permissionResult?.invoke(false)
        permissionResult = result
        askPermissions.launch(permissions)
    }
}
