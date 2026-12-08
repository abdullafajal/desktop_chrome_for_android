package dev.deskbrowser.app.ui

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Store
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import dev.deskbrowser.app.BrowserState
import dev.deskbrowser.app.BuildConfig
import dev.deskbrowser.app.Urls
import dev.deskbrowser.app.ext.ExtensionPopup
import dev.deskbrowser.app.ext.ExtensionUi
import dev.deskbrowser.app.gecko.ActivityBridge
import org.mozilla.geckoview.WebExtension
import kotlin.math.roundToInt

/** Loads an extension icon (tab-specific action icon, else the add-on icon). */
@Composable
fun rememberExtensionIcon(ui: ExtensionUi, action: WebExtension.Action?, size: Dp): ImageBitmap? {
    var bitmap by remember(ui.extension, action) { mutableStateOf<ImageBitmap?>(null) }
    val px = with(LocalDensity.current) { size.roundToPx() }
    LaunchedEffect(ui.extension, action) {
        val image = action?.icon ?: ui.extension.metaData.icon
        runCatching {
            image?.getBitmap(px)?.accept({ b -> if (b != null) bitmap = b.asImageBitmap() }, { })
        }
    }
    return bitmap
}

@Composable
fun ExtensionIcon(ui: ExtensionUi, action: WebExtension.Action?, size: Dp) {
    val icon = rememberExtensionIcon(ui, action, size)
    if (icon != null) {
        Image(icon, ui.name, Modifier.size(size))
    } else {
        Box(Modifier.size(size).clip(CircleShape).background(Palette.omnibox), contentAlignment = Alignment.Center) {
            Text(ui.name.take(1).uppercase(), fontSize = (size.value * 0.55f).sp, color = Palette.icon, fontWeight = FontWeight.Bold)
        }
    }
}

/** A toolbar button for an extension's browser action, with its badge. */
@Composable
fun ExtensionActionButton(browser: BrowserState, ui: ExtensionUi, anchors: PopupAnchors?) {
    val action = ui.actionFor(browser.selected?.session)
    val enabled = action?.enabled != false
    Box(
        Modifier
            .size(36.dp)
            .onGloballyPositioned { anchors?.update(ui.id, it.boundsInRoot()) }
            .clip(CircleShape)
            .clickable(enabled = enabled) { browser.extensions.click(ui) },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(20.dp)) { ExtensionIcon(ui, action, 20.dp) }
        Badge(action, Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun Badge(action: WebExtension.Action?, modifier: Modifier) {
    val text = action?.badgeText?.takeIf { it.isNotEmpty() } ?: return
    val bg = action.badgeBackgroundColor?.let { Color(it) } ?: Color(0xFF5F6368)
    val fg = action.badgeTextColor?.let { Color(it) } ?: Color.White
    Box(
        modifier
            .padding(end = 1.dp, bottom = 3.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .padding(horizontal = 3.dp),
    ) {
        Text(text.take(4), color = fg, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Pinned extensions on the desktop toolbar, as in desktop Chrome. */
@Composable
fun PinnedExtensions(browser: BrowserState, anchors: PopupAnchors) {
    for (ui in browser.extensions.installed) {
        if (ui.pinned && ui.enabled && ui.action != null) ExtensionActionButton(browser, ui, anchors)
    }
}

/** The puzzle-piece button: lists every extension, pin/unpin, open, manage. */
@Composable
fun ExtensionsMenuButton(browser: BrowserState, anchors: PopupAnchors?, size: Dp = 36.dp) {
    var open by remember { mutableStateOf(false) }
    val extensions = browser.extensions
    Box(Modifier.onGloballyPositioned { coords ->
        // Unpinned extensions' popups hang from the puzzle button.
        anchors?.update(PUZZLE, coords.boundsInRoot())
    }) {
        ToolIcon(Icons.Rounded.Extension, "Extensions", size = size) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = 260.dp)) {
            Text(
                "Extensions",
                fontWeight = FontWeight.Medium,
                color = Palette.text,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (extensions.installed.isEmpty()) {
                Text(
                    "No extensions installed.",
                    color = Palette.muted, fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            for (ui in extensions.installed.filter { it.enabled }) {
                val action = ui.actionFor(browser.selected?.session)
                DropdownMenuItem(
                    text = { Text(ui.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { ExtensionIcon(ui, action, 20.dp) },
                    trailingIcon = {
                        if (anchors != null && ui.action != null) {
                            ToolIcon(
                                if (ui.pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                                if (ui.pinned) "Unpin" else "Pin",
                                size = 32.dp,
                                tint = if (ui.pinned) Palette.accent else Palette.icon,
                            ) { extensions.setPinned(ui, !ui.pinned) }
                        }
                    },
                    onClick = {
                        open = false
                        if (anchors != null && !ui.pinned) {
                            anchors.bounds[PUZZLE]?.let { anchors.bounds[ui.id] = it }
                        }
                        extensions.click(ui)
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Manage extensions") },
                leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                onClick = { open = false; browser.showExtensions = true },
            )
        }
    }
}

private const val PUZZLE = "__puzzle__"

// ================================================================== popups

/**
 * Landscape: the popup hangs under its toolbar button like desktop Chrome
 * (right-aligned to the button, kept on screen), sized to fit the window.
 */
@Composable
fun DesktopPopup(browser: BrowserState, popup: ExtensionPopup, anchors: PopupAnchors) {
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .pointerInput(popup) { detectTapGestures { browser.extensions.closePopup() } },
    ) {
        val density = LocalDensity.current
        val anchor: Rect? = anchors.bounds[popup.ui.id] ?: anchors.bounds[PUZZLE]
        val margin = 8.dp
        val topPx = anchor?.bottom ?: with(density) { 96.dp.toPx() }
        val top = with(density) { topPx.toDp() } + 2.dp
        // Chrome caps popups at 800x600; on a phone in landscape the height is what limits us.
        val width = min(400.dp, maxWidth - margin * 2)
        val height = min(600.dp, maxHeight - top - margin).coerceAtLeast(160.dp)
        val widthPx = with(density) { width.toPx() }
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val marginPx = with(density) { margin.toPx() }
        val rightPx = anchor?.right ?: (maxWidthPx - marginPx)
        val leftPx = (rightPx - widthPx).coerceIn(marginPx, (maxWidthPx - widthPx - marginPx).coerceAtLeast(marginPx))

        val appear = remember(popup) { MutableTransitionState(false).apply { targetState = true } }
        AnimatedVisibility(
            visibleState = appear,
            enter = fadeIn() + scaleIn(initialScale = 0.95f, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0f)),
            modifier = Modifier.offset { IntOffset(leftPx.roundToInt(), with(density) { top.roundToPx() }) },
        ) {
            Surface(
                Modifier
                    .size(width, height)
                    // Swallow taps so they don't reach the dismiss layer.
                    .pointerInput(Unit) { detectTapGestures { } },
                shape = RoundedCornerShape(8.dp),
                shadowElevation = 8.dp,
                color = Color.White,
            ) {
                SessionView(popup.session, Modifier.fillMaxSize())
            }
        }
    }
}

/** Landscape, side-panel extensions: docked on the right, full height, like Chrome's side panel. */
@Composable
fun SidePanel(browser: BrowserState, popup: ExtensionPopup) {
    Box(Modifier.fillMaxHeight()) {
        val screenWidth = LocalConfiguration.current.screenWidthDp.dp
        val width = min(400.dp, screenWidth * 0.42f)
        Row(Modifier.fillMaxHeight().width(width)) {
            Box(Modifier.fillMaxHeight().width(1.dp).background(Palette.divider))
            Column(Modifier.fillMaxHeight().weight(1f).background(Color.White)) {
                Row(
                    Modifier.fillMaxWidth().height(44.dp).padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ExtensionIcon(popup.ui, popup.ui.actionFor(browser.selected?.session), 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        popup.ui.name, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    ToolIcon(Icons.Rounded.Close, "Close side panel", size = 32.dp) { browser.extensions.closePopup() }
                }
                HorizontalDivider(color = Palette.divider)
                SessionView(popup.session, Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

/** Portrait: the popup opens as a bottom sheet with the extension's name. */
@Composable
fun MobilePopupSheet(browser: BrowserState, popup: ExtensionPopup) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            .pointerInput(popup) { detectTapGestures { browser.extensions.closePopup() } },
        contentAlignment = Alignment.BottomCenter,
    ) {
        val appear = remember(popup) { MutableTransitionState(false).apply { targetState = true } }
        AnimatedVisibility(visibleState = appear, enter = slideInVertically { it / 3 } + fadeIn()) {
            Surface(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.75f)
                    .pointerInput(Unit) { detectTapGestures { } },
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                color = Color.White,
            ) {
                Column(Modifier.navigationBarsPadding()) {
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.divider))
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ExtensionIcon(popup.ui, popup.ui.actionFor(browser.selected?.session), 22.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(popup.ui.name, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        ToolIcon(Icons.Rounded.Close, "Close") { browser.extensions.closePopup() }
                    }
                    HorizontalDivider(color = Palette.divider)
                    SessionView(popup.session, Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
    }
}

// ========================================================= manage screen

@Composable
fun ExtensionsScreen(browser: BrowserState, bridge: ActivityBridge, modifier: Modifier) {
    val extensions = browser.extensions
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolIcon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", size = 44.dp) { browser.showExtensions = false }
            Text("Extensions", fontSize = 20.sp, fontWeight = FontWeight.Medium, color = Palette.text)
        }
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Text(
                    if (BuildConfig.UNSIGNED_EXTENSIONS)
                        "Add extensions from Firefox Add-ons or straight from the Chrome Web Store. " +
                            "Open an extension's page and tap Add."
                    else
                        "Add extensions from Firefox Add-ons (uBlock Origin, Dark Reader, Bitwarden and thousands more). " +
                            "Chrome Web Store installs need the Nightly build.",
                    color = Palette.muted, fontSize = 13.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { browser.showExtensions = false; browser.newTab(Urls.ADDONS) }) {
                        Icon(Icons.Rounded.Store, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Firefox Add-ons")
                    }
                    OutlinedButton(onClick = { browser.showExtensions = false; browser.newTab(Urls.CHROME_STORE) }) {
                        Icon(Icons.Rounded.Store, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Chrome Web Store")
                    }
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = {
                    bridge.pickFiles(arrayOf("*/*"), false) { uris -> uris.firstOrNull()?.let { extensions.installFromFile(it) } }
                }) {
                    Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text("Install from file (.xpi, .zip, .crx)")
                }
            }
            if (extensions.installed.isEmpty()) {
                item { Text("No extensions installed yet.", color = Palette.text, modifier = Modifier.padding(top = 12.dp)) }
            }
            items(extensions.installed, key = { it.id }) { ui -> ExtensionCard(browser, ui) }
        }
    }
}

@Composable
private fun ExtensionCard(browser: BrowserState, ui: ExtensionUi) {
    val extensions = browser.extensions
    val meta = ui.extension.metaData
    Surface(shape = RoundedCornerShape(12.dp), color = Palette.omnibox) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ExtensionIcon(ui, null, 36.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(ui.name, fontWeight = FontWeight.Medium, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Version ${meta.version}", fontSize = 12.sp, color = Palette.muted)
                }
                Switch(checked = ui.enabled, onCheckedChange = { extensions.setEnabled(ui, it) })
            }
            meta.description?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, fontSize = 13.sp, color = Palette.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!meta.optionsPageUrl.isNullOrBlank()) {
                    TextButton(onClick = { extensions.openOptions(ui) }) { Text("Options") }
                }
                if (ui.action != null) {
                    TextButton(onClick = { extensions.setPinned(ui, !ui.pinned) }) {
                        Text(if (ui.pinned) "Unpin from toolbar" else "Pin to toolbar")
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { extensions.uninstall(ui) }) { Text("Remove") }
            }
        }
    }
}
