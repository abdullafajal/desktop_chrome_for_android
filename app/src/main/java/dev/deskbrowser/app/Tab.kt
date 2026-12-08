package dev.deskbrowser.app

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.mozilla.geckoview.GeckoSession

class Tab(val id: Long, val session: GeckoSession) {
    var url by mutableStateOf("")
    var title by mutableStateOf("")
    var progress by mutableIntStateOf(100)
    var loading by mutableStateOf(false)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var secure by mutableStateOf(false)
    var thumbnail by mutableStateOf<Bitmap?>(null)

    /** null = follow the layout (landscape = desktop site, portrait = mobile site). */
    var desktopOverride by mutableStateOf<Boolean?>(null)

    /** The UA/viewport mode currently applied to the session. */
    var appliedDesktop: Boolean? = null

    /** URL restored from the last run, loaded the first time the tab is shown. */
    var pendingUrl: String? = null

    val isNewTabPage: Boolean
        get() = pendingUrl == null && (url.isBlank() || url == "about:blank") && !loading

    val displayTitle: String
        get() = when {
            title.isNotBlank() -> title
            pendingUrl != null -> pendingUrl!!
            isNewTabPage -> "New tab"
            else -> url
        }
}
