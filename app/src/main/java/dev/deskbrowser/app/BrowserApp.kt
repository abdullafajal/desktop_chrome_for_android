package dev.deskbrowser.app

import android.app.Application
import dev.deskbrowser.app.ext.ExtensionManager
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File

class BrowserApp : Application() {

    /** One Gecko engine per process; created lazily from the UI process only. */
    val runtime: GeckoRuntime by lazy { createRuntime() }

    /** Set by the Activity before first use so restored tabs open in the right mode. */
    var initialDesktop = false

    val browser: BrowserState by lazy { BrowserState(this, runtime, initialDesktop) }

    val extensions: ExtensionManager by lazy { browser.extensions }

    private fun createRuntime(): GeckoRuntime {
        val builder = GeckoRuntimeSettings.Builder()
            .aboutConfigEnabled(true)
            .consoleOutput(BuildConfig.DEBUG)
            .extensionsWebAPIEnabled(true)

        if (BuildConfig.UNSIGNED_EXTENSIONS) {
            // Nightly GeckoView honours this pref (release builds force signing on),
            // which is what lets converted Chrome Web Store extensions install.
            val config = File(filesDir, "geckoview-config.yaml")
            config.writeText(
                """
                prefs:
                  xpinstall.signatures.required: false
                  extensions.langpacks.signatures.required: false
                """.trimIndent() + "\n"
            )
            builder.configFilePath(config.absolutePath)
        }
        return GeckoRuntime.create(this, builder.build())
    }
}
