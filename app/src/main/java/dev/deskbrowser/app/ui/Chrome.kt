package dev.deskbrowser.app.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deskbrowser.app.BrowserState
import dev.deskbrowser.app.Tab
import dev.deskbrowser.app.Urls
import dev.deskbrowser.app.gecko.ActivityBridge

// =================================================================== desktop

/** Landscape: tab strip on top, then a toolbar with navigation, omnibox, extensions and menu. */
@Composable
fun DesktopChrome(browser: BrowserState, anchors: PopupAnchors) {
    Column(Modifier.fillMaxWidth().background(Palette.strip)) {
        TabStrip(browser)
        val tab = browser.selected
        Row(
            Modifier.fillMaxWidth().height(46.dp).background(Palette.toolbar).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolIcon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", enabled = tab?.canGoBack == true) { tab?.session?.goBack() }
            ToolIcon(Icons.AutoMirrored.Rounded.ArrowForward, "Forward", enabled = tab?.canGoForward == true) { tab?.session?.goForward() }
            if (tab?.loading == true) {
                ToolIcon(Icons.Rounded.Close, "Stop") { tab.session.stop() }
            } else {
                ToolIcon(Icons.Rounded.Refresh, "Reload", enabled = tab != null) { tab?.session?.reload() }
            }
            ToolIcon(Icons.Rounded.Home, "Home") { browser.load(Urls.NEW_TAB, tab) }
            Spacer(Modifier.width(6.dp))
            Omnibox(browser, tab, Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            PinnedExtensions(browser, anchors)
            ExtensionsMenuButton(browser, anchors)
            MainMenuButton(browser, null)
        }
        ProgressLine(tab)
        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.divider))
    }
}

@Composable
private fun TabStrip(browser: BrowserState) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(40.dp).padding(start = 8.dp, top = 6.dp)) {
        val count = browser.tabs.size.coerceAtLeast(1)
        // Tabs shrink as you open more, like desktop Chrome, then the strip scrolls.
        val tabWidth: Dp = ((maxWidth - 48.dp) / count).coerceIn(80.dp, 232.dp)
        Row(verticalAlignment = Alignment.Bottom) {
            Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState())) {
                for (tab in browser.tabs) {
                    DesktopTab(browser, tab, tab.id == browser.selectedId, tabWidth)
                }
            }
            ToolIcon(Icons.Rounded.Add, "New tab", size = 32.dp, modifier = Modifier.padding(start = 4.dp, bottom = 1.dp)) {
                browser.newTab(null)
            }
        }
    }
}

@Composable
private fun DesktopTab(browser: BrowserState, tab: Tab, selected: Boolean, width: Dp) {
    Row(
        Modifier
            .width(width)
            .height(34.dp)
            .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
            .background(if (selected) Palette.toolbar else Color.Transparent)
            .clickable { browser.select(tab) }
            .padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SiteAvatar(tab)
        Spacer(Modifier.width(8.dp))
        Text(
            tab.displayTitle,
            fontSize = 12.sp,
            color = Palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected || width >= 110.dp) {
            ToolIcon(Icons.Rounded.Close, "Close tab", size = 22.dp) { browser.closeTab(tab) }
        }
        if (!selected) Box(Modifier.width(1.dp).fillMaxHeight(0.5f).background(Palette.muted.copy(alpha = 0.4f)))
    }
}

// ==================================================================== mobile

/** Portrait: a single address bar at the top… */
@Composable
fun MobileTopBar(browser: BrowserState, anchors: PopupAnchors) {
    val tab = browser.selected
    Column(Modifier.fillMaxWidth().background(Palette.toolbar)) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Omnibox(browser, tab, Modifier.weight(1f), height = 42.dp)
            if (tab?.loading == true) {
                ToolIcon(Icons.Rounded.Close, "Stop") { tab.session.stop() }
            } else {
                ToolIcon(Icons.Rounded.Refresh, "Reload", enabled = tab != null) { tab?.session?.reload() }
            }
        }
        ProgressLine(tab)
    }
}

/** …and thumb-reach controls at the bottom. */
@Composable
fun MobileBottomBar(browser: BrowserState, bridge: ActivityBridge) {
    val tab = browser.selected
    Column(Modifier.fillMaxWidth().background(Palette.toolbar)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.divider))
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val m = Modifier.weight(1f)
            Box(m, contentAlignment = Alignment.Center) {
                ToolIcon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", enabled = tab?.canGoBack == true, size = 44.dp) { tab?.session?.goBack() }
            }
            Box(m, contentAlignment = Alignment.Center) {
                ToolIcon(Icons.AutoMirrored.Rounded.ArrowForward, "Forward", enabled = tab?.canGoForward == true, size = 44.dp) { tab?.session?.goForward() }
            }
            Box(m, contentAlignment = Alignment.Center) {
                ToolIcon(Icons.Rounded.Add, "New tab", size = 44.dp) { browser.newTab(null) }
            }
            Box(m, contentAlignment = Alignment.Center) {
                TabCountButton(browser.tabs.size) { browser.showTabSwitcher = true }
            }
            Box(m, contentAlignment = Alignment.Center) {
                ExtensionsMenuButton(browser, null, size = 44.dp)
            }
            Box(m, contentAlignment = Alignment.Center) {
                MainMenuButton(browser, bridge, size = 44.dp)
            }
        }
    }
}

@Composable
private fun TabCountButton(count: Int, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(22.dp).border(2.dp, Palette.icon, RoundedCornerShape(5.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (count > 99) "99+" else count.toString(), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Palette.icon)
        }
    }
}

// ===================================================================== menu

@Composable
fun MainMenuButton(browser: BrowserState, bridge: ActivityBridge?, size: Dp = 36.dp) {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val tab = browser.selected
    Box {
        ToolIcon(Icons.Rounded.MoreVert, "Menu", size = size) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("New tab") },
                leadingIcon = { Icon(Icons.Rounded.Add, null) },
                onClick = { open = false; browser.newTab(null) },
            )
            DropdownMenuItem(
                text = { Text("Tabs (${browser.tabs.size})") },
                leadingIcon = { Icon(Icons.Rounded.Tab, null) },
                onClick = { open = false; browser.showTabSwitcher = true },
            )
            if (tab != null) {
                val desktopSite = browser.isDesktopSite(tab)
                DropdownMenuItem(
                    text = { Text("Desktop site") },
                    leadingIcon = { Icon(if (desktopSite) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank, null) },
                    onClick = { open = false; browser.toggleDesktopSite(tab) },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Extensions") },
                leadingIcon = { Icon(Icons.Rounded.Extension, null) },
                onClick = { open = false; browser.showExtensions = true },
            )
            DropdownMenuItem(
                text = { Text("Advanced settings") },
                leadingIcon = { Icon(Icons.Rounded.Tune, null) },
                onClick = { open = false; browser.newTab("about:config") },
            )
            if (tab != null && tab.url.startsWith("http")) {
                DropdownMenuItem(
                    text = { Text("Share") },
                    leadingIcon = { Icon(Icons.Rounded.Share, null) },
                    onClick = {
                        open = false
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, tab.url)
                        context.startActivity(Intent.createChooser(send, null))
                    },
                )
            }
            if (tab != null) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Close tab") },
                    leadingIcon = { Icon(Icons.Rounded.Close, null) },
                    onClick = { open = false; browser.closeTab(tab) },
                )
            }
        }
    }
}
