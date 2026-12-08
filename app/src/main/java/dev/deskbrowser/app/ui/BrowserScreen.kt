package dev.deskbrowser.app.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.deskbrowser.app.BrowserState
import dev.deskbrowser.app.gecko.ActivityBridge

/** Where each extension's toolbar button is, so its popup can hang below it. */
class PopupAnchors {
    val bounds = mutableStateMapOf<String, Rect>()

    /** Only writes on change, so layout callbacks don't cause endless recomposition. */
    fun update(id: String, rect: Rect) {
        if (bounds[id] != rect) bounds[id] = rect
    }
}

@Composable
fun BrowserScreen(browser: BrowserState, bridge: ActivityBridge) {
    val configuration = LocalConfiguration.current
    // Landscape = desktop browser, portrait = phone browser.
    val desktop = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    LaunchedEffect(desktop) { browser.setLayout(desktop) }

    val anchors = remember { PopupAnchors() }
    val tab = browser.selected
    val extensions = browser.extensions

    // Full-screen video: hide the system bars too.
    val view = LocalView.current
    LaunchedEffect(browser.fullscreen) {
        val window = (view.context as? android.app.Activity)?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (browser.fullscreen) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Back: innermost thing first (declared last = highest priority).
    BackHandler(enabled = tab?.canGoBack == true) { tab?.session?.goBack() }
    BackHandler(enabled = browser.fullscreen) { tab?.session?.exitFullScreen() }
    BackHandler(enabled = browser.showTabSwitcher) { browser.showTabSwitcher = false }
    BackHandler(enabled = browser.showExtensions) { browser.showExtensions = false }
    BackHandler(enabled = extensions.popup != null) { extensions.closePopup() }

    Box(Modifier.fillMaxSize().background(if (desktop) Palette.strip else Palette.toolbar)) {
        val padding = if (browser.fullscreen) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        Column(Modifier.fillMaxSize().then(padding)) {
            if (!browser.fullscreen) {
                if (desktop) DesktopChrome(browser, anchors) else MobileTopBar(browser, anchors)
            }
            val panel = extensions.popup?.takeIf { desktop && it.ui.sidePanel && !browser.fullscreen }
            if (panel != null) {
                // Chrome-style side panel: the page shrinks, the panel docks on the right.
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    PageArea(browser, Modifier.fillMaxHeight().weight(1f))
                    SidePanel(browser, panel)
                }
            } else {
                PageArea(browser, Modifier.fillMaxWidth().weight(1f))
            }
            if (!desktop && !browser.fullscreen) MobileBottomBar(browser, bridge)
        }

        if (browser.showTabSwitcher) {
            TabSwitcher(browser, Modifier.fillMaxSize().then(padding))
        }
        if (browser.showExtensions) {
            ExtensionsScreen(browser, bridge, Modifier.fillMaxSize().background(Color.White).then(padding))
        }
        extensions.popup?.let { popup ->
            when {
                desktop && popup.ui.sidePanel -> Unit // docked in the layout above
                desktop -> DesktopPopup(browser, popup, anchors)
                else -> MobilePopupSheet(browser, popup)
            }
        }
        BusyNote(browser, Modifier.then(padding))
    }

    Dialogs(browser.prompts)
}
