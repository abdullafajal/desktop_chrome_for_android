package dev.deskbrowser.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Desktop-browser palette (light). */
object Palette {
    val strip = Color(0xFFDEE1E6)      // tab strip behind the tabs
    val toolbar = Color(0xFFFFFFFF)    // active tab + toolbar
    val omnibox = Color(0xFFF1F3F4)
    val text = Color(0xFF202124)
    val icon = Color(0xFF5F6368)
    val muted = Color(0xFF80868B)
    val accent = Color(0xFF1A73E8)
    val divider = Color(0xFFDADCE0)
    val hover = Color(0x14000000)
}

@Composable
fun BrowserTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Palette.accent,
            onPrimary = Color.White,
            surface = Color.White,
            onSurface = Palette.text,
            background = Color.White,
            onBackground = Palette.text,
            secondaryContainer = Color(0xFFD3E3FD),
            onSecondaryContainer = Color(0xFF041E49),
        ),
        content = content,
    )
}
