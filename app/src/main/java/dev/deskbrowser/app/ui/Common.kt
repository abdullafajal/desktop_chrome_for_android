package dev.deskbrowser.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.deskbrowser.app.BrowserState
import dev.deskbrowser.app.Tab
import dev.deskbrowser.app.Urls
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

@Composable
fun ToolIcon(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 36.dp,
    tint: Color = Palette.icon,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(20.dp), tint = if (enabled) tint else tint.copy(alpha = 0.35f))
    }
}

/** Address bar: shows the host when idle, the full URL (selected) while editing. */
@Composable
fun Omnibox(browser: BrowserState, tab: Tab?, modifier: Modifier = Modifier, height: Dp = 36.dp) {
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(TextFieldValue("")) }
    val focus = LocalFocusManager.current
    val url = tab?.url ?: ""

    LaunchedEffect(url, editing, tab?.id) {
        if (!editing) text = TextFieldValue(Urls.display(tab?.pendingUrl ?: url))
    }

    Row(
        modifier
            .height(height)
            .clip(RoundedCornerShape(height / 2))
            .background(Palette.omnibox)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = when {
            editing || tab == null || tab.isNewTabPage -> Icons.Rounded.Search
            url.startsWith("moz-extension:") -> Icons.Rounded.Extension
            tab.secure -> Icons.Rounded.Lock
            else -> Icons.Rounded.Info
        }
        Icon(icon, null, Modifier.size(16.dp), tint = Palette.icon)
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            textStyle = TextStyle(color = Palette.text, fontSize = 14.sp),
            cursorBrush = SolidColor(Palette.accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = {
                browser.load(text.text, tab)
                focus.clearFocus()
            }),
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { state ->
                    if (state.isFocused && !editing) {
                        editing = true
                        val full = (tab?.pendingUrl ?: url).takeUnless { it == Urls.NEW_TAB } ?: ""
                        text = TextFieldValue(full, TextRange(0, full.length))
                    } else if (!state.isFocused && editing) {
                        editing = false
                    }
                },
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.text.isEmpty()) {
                        Text("Search Google or type a URL", color = Palette.muted, fontSize = 14.sp, maxLines = 1)
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
fun ProgressLine(tab: Tab?) {
    val loading = tab?.loading == true
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        AnimatedVisibility(loading, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(Palette.divider)) {
                Box(
                    Modifier
                        .fillMaxWidth(((tab?.progress ?: 0).coerceIn(5, 100)) / 100f)
                        .height(2.dp)
                        .background(Palette.accent)
                )
            }
        }
    }
}

/** Letter avatar used for tabs without a favicon. */
@Composable
fun SiteAvatar(tab: Tab, size: Dp = 16.dp) {
    val letter = Urls.host(tab.pendingUrl ?: tab.url).removePrefix("www.").firstOrNull()?.uppercaseChar() ?: '•'
    Box(
        Modifier.size(size).clip(CircleShape).background(if (tab.isNewTabPage) Palette.divider else Palette.accent),
        contentAlignment = Alignment.Center,
    ) {
        Text(letter.toString(), color = Color.White, fontSize = (size.value * 0.6f).sp, fontWeight = FontWeight.Bold)
    }
}

// ------------------------------------------------------------------ page

@Composable
fun PageArea(browser: BrowserState, modifier: Modifier) {
    val tab = browser.selected
    Column(modifier.background(Color.White)) {
        val storeId = tab?.let { Urls.chromeStoreId(it.url) }
        if (storeId != null) ChromeStoreBanner(browser, storeId)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (tab != null) {
                MainGeckoView(browser, tab, Modifier.fillMaxSize())
                if (tab.isNewTabPage) NewTabPage(browser, tab, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun MainGeckoView(browser: BrowserState, tab: Tab, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context -> GeckoView(context).also { browser.geckoView = it } },
        update = { view -> showSession(view, tab.session, browser) },
        onRelease = { view ->
            if (browser.geckoView === view) browser.geckoView = null
            view.releaseSession()
        },
    )
}

/** GeckoView only accepts an open session; sessions Gecko opens itself appear a moment later. */
private fun showSession(view: GeckoView, session: GeckoSession, browser: BrowserState, tries: Int = 0) {
    if (view.session === session) return
    if (browser.selected?.session !== session) return
    if (session.isOpen) {
        view.releaseSession()
        view.setSession(session)
        session.setActive(true)
        browser.runtime.webExtensionController.setTabActive(session, true)
    } else if (tries < 100) {
        view.postDelayed({ showSession(view, session, browser, tries + 1) }, 30)
    }
}

/** Renders a session in its own view (extension popups). TextureView so it can float over the page. */
@Composable
fun SessionView(session: GeckoSession, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            GeckoView(context).apply {
                setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)
                setSession(session)
            }
        },
        update = { view ->
            if (view.session !== session && session.isOpen) {
                view.releaseSession(); view.setSession(session)
            }
        },
        onRelease = { it.releaseSession() },
    )
}

@Composable
private fun ChromeStoreBanner(browser: BrowserState, id: String) {
    val installed = browser.extensions.installed.any { it.id.startsWith("$id@") }
    Row(
        Modifier.fillMaxWidth().background(Color(0xFFE8F0FE)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Extension, null, tint = Palette.accent, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            if (installed) "This Chrome extension is installed." else "Add this Chrome extension to this browser.",
            color = Palette.text, fontSize = 14.sp, modifier = Modifier.weight(1f),
        )
        if (installed) {
            // Re-converting picks up compatibility fixes made since it was added.
            TextButton(onClick = { browser.extensions.installFromChromeStore(id) }) { Text("Reinstall") }
        } else {
            Button(onClick = { browser.extensions.installFromChromeStore(id) }) { Text("Add extension") }
        }
    }
}

private data class Shortcut(val label: String, val url: String)

private val shortcuts = listOf(
    Shortcut("Google", "https://www.google.com/"),
    Shortcut("YouTube", "https://www.youtube.com/"),
    Shortcut("Wikipedia", "https://www.wikipedia.org/"),
    Shortcut("GitHub", "https://github.com/"),
    Shortcut("Firefox Add-ons", Urls.ADDONS),
    Shortcut("Chrome Web Store", Urls.CHROME_STORE),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewTabPage(browser: BrowserState, tab: Tab, modifier: Modifier) {
    Column(
        modifier.background(Color.White).verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(32.dp))
        Text("Desktop Browser", fontSize = 28.sp, color = Palette.text, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(20.dp))
        Omnibox(browser, tab, Modifier.widthIn(max = 560.dp).fillMaxWidth(), height = 48.dp)
        Spacer(Modifier.height(28.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.widthIn(max = 600.dp),
        ) {
            for (s in shortcuts) {
                Column(
                    Modifier
                        .width(88.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { browser.load(s.url, tab) }
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(Palette.omnibox),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(s.label.first().toString(), color = Palette.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(s.label, fontSize = 12.sp, color = Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        val count = browser.extensions.installed.size
        Text(
            if (count == 0) "No extensions yet. Open Extensions from the menu to add some."
            else "$count extension${if (count == 1) "" else "s"} installed",
            color = Palette.muted, fontSize = 13.sp,
        )
    }
}

@Composable
fun BusyNote(browser: BrowserState, modifier: Modifier) {
    val text = browser.extensions.busy ?: return
    Box(modifier.fillMaxSize().padding(bottom = 72.dp), contentAlignment = Alignment.BottomCenter) {
        Surface(shape = RoundedCornerShape(24.dp), color = Palette.text, shadowElevation = 6.dp) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(text, color = Color.White, fontSize = 14.sp)
            }
        }
    }
}
