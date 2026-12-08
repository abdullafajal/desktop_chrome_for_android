package dev.deskbrowser.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deskbrowser.app.BrowserState
import dev.deskbrowser.app.Tab

/** Grid of open tabs (phone layout; also reachable from the menu in landscape). */
@Composable
fun TabSwitcher(browser: BrowserState, modifier: Modifier) {
    Column(modifier.background(Palette.strip)) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { browser.newTab(null) }) {
                Icon(Icons.Rounded.Add, null)
                Spacer(Modifier.width(4.dp))
                Text("New tab")
            }
            Spacer(Modifier.weight(1f))
            Text("${browser.tabs.size} tabs", color = Palette.text, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { browser.showTabSwitcher = false }) { Text("Done") }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(160.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(browser.tabs, key = { it.id }) { tab -> TabCard(browser, tab, tab.id == browser.selectedId) }
        }
    }
}

@Composable
private fun TabCard(browser: BrowserState, tab: Tab, selected: Boolean) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .clip(shape)
            .border(if (selected) 3.dp else 0.dp, if (selected) Palette.accent else Color.Transparent, shape)
            .background(Color.White)
            .clickable { browser.select(tab) },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            SiteAvatar(tab)
            Spacer(Modifier.width(6.dp))
            Text(
                tab.displayTitle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f), color = Palette.text,
            )
            ToolIcon(Icons.Rounded.Close, "Close tab", size = 36.dp) { browser.closeTab(tab) }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(0.8f).background(Palette.omnibox)) {
            val thumb = tab.thumbnail
            if (thumb != null) {
                Image(
                    thumb.asImageBitmap(), null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    if (tab.isNewTabPage) "New tab" else tab.displayTitle,
                    color = Palette.muted, fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.Center).padding(12.dp),
                )
            }
        }
    }
}
