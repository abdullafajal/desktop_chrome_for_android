package dev.deskbrowser.app.gecko

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import dev.deskbrowser.app.Urls
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse

/** A dialog the UI must show. Resolved exactly once through its callback. */
sealed class DialogRequest {
    class Alert(val title: String?, val message: String?, val done: () -> Unit) : DialogRequest()

    class Confirm(
        val title: String?,
        val message: String?,
        val positive: String = "OK",
        val negative: String = "Cancel",
        val result: (Boolean) -> Unit,
    ) : DialogRequest()

    class Text(
        val title: String?,
        val message: String?,
        val initial: String,
        val result: (String?) -> Unit,
    ) : DialogRequest()

    class Auth(
        val title: String?,
        val message: String?,
        val passwordOnly: Boolean,
        val result: (Pair<String, String>?) -> Unit,
    ) : DialogRequest()

    class Choice(
        val title: String?,
        val multiple: Boolean,
        val items: List<ChoiceItem>,
        val result: (List<String>?) -> Unit,
    ) : DialogRequest()

    class Install(
        val name: String,
        val permissions: List<String>,
        val isUpdate: Boolean,
        val result: (Boolean) -> Unit,
    ) : DialogRequest()
}

data class ChoiceItem(
    val id: String,
    val label: String,
    val selected: Boolean,
    val enabled: Boolean,
    val header: Boolean,
)

/** Things only the Activity can do (pick files, ask Android for permissions). */
interface ActivityBridge {
    fun pickFiles(mimeTypes: Array<String>, multiple: Boolean, result: (List<Uri>) -> Unit)
    fun requestAndroidPermissions(permissions: Array<String>, result: (Boolean) -> Unit)
}

/** Queue of dialogs shown by the UI, plus the Gecko delegates that feed it. */
class Prompts(private val context: Context) {
    val queue = mutableStateListOf<DialogRequest>()
    var bridge: ActivityBridge? = null

    fun show(request: DialogRequest) {
        queue.add(request)
    }

    fun finish(request: DialogRequest) {
        queue.remove(request)
    }

    private fun allowOrDeny(ok: Boolean) = if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY

    val promptDelegate: PromptDelegate = object : PromptDelegate {
        override fun onAlertPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.AlertPrompt,
        ): GeckoResult<PromptResponse>? {
            val result = GeckoResult<PromptResponse>()
            show(DialogRequest.Alert(prompt.title, prompt.message) { result.complete(prompt.dismiss()) })
            return result
        }

        override fun onButtonPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.ButtonPrompt,
        ): GeckoResult<PromptResponse>? {
            val result = GeckoResult<PromptResponse>()
            show(DialogRequest.Confirm(prompt.title, prompt.message) { ok ->
                result.complete(
                    prompt.confirm(
                        if (ok) PromptDelegate.ButtonPrompt.Type.POSITIVE
                        else PromptDelegate.ButtonPrompt.Type.NEGATIVE
                    )
                )
            })
            return result
        }

        override fun onTextPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.TextPrompt,
        ): GeckoResult<PromptResponse>? {
            val result = GeckoResult<PromptResponse>()
            show(DialogRequest.Text(prompt.title, prompt.message, prompt.defaultValue ?: "") { text ->
                result.complete(if (text == null) prompt.dismiss() else prompt.confirm(text))
            })
            return result
        }

        override fun onAuthPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.AuthPrompt,
        ): GeckoResult<PromptResponse>? {
            val result = GeckoResult<PromptResponse>()
            val passwordOnly =
                (prompt.authOptions.flags and PromptDelegate.AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD) != 0
            show(DialogRequest.Auth(prompt.title, prompt.message, passwordOnly) { creds ->
                result.complete(
                    when {
                        creds == null -> prompt.dismiss()
                        passwordOnly -> prompt.confirm(creds.second)
                        else -> prompt.confirm(creds.first, creds.second)
                    }
                )
            })
            return result
        }

        override fun onChoicePrompt(
            session: GeckoSession,
            prompt: PromptDelegate.ChoicePrompt,
        ): GeckoResult<PromptResponse>? {
            val result = GeckoResult<PromptResponse>()
            val all = mutableMapOf<String, PromptDelegate.ChoicePrompt.Choice>()
            val items = mutableListOf<ChoiceItem>()
            fun walk(choices: Array<out PromptDelegate.ChoicePrompt.Choice>) {
                for (c in choices) {
                    if (c.separator) continue
                    val group = c.items
                    if (group != null) {
                        items += ChoiceItem(c.id, c.label, false, false, header = true)
                        walk(group)
                    } else {
                        all[c.id] = c
                        items += ChoiceItem(c.id, c.label, c.selected, !c.disabled, header = false)
                    }
                }
            }
            walk(prompt.choices)
            val multiple = prompt.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE
            show(DialogRequest.Choice(prompt.title, multiple, items) { ids ->
                val picked = ids?.mapNotNull { all[it] }
                result.complete(
                    when {
                        picked == null -> prompt.dismiss()
                        multiple -> prompt.confirm(picked.toTypedArray())
                        picked.isEmpty() -> prompt.dismiss()
                        else -> prompt.confirm(picked.first())
                    }
                )
            })
            return result
        }

        override fun onFilePrompt(
            session: GeckoSession,
            prompt: PromptDelegate.FilePrompt,
        ): GeckoResult<PromptResponse>? {
            val bridge = bridge ?: return GeckoResult.fromValue(prompt.dismiss())
            val result = GeckoResult<PromptResponse>()
            val mimes = prompt.mimeTypes?.filter { it.contains('/') }?.toTypedArray()
                ?.takeIf { it.isNotEmpty() } ?: arrayOf("*/*")
            val multiple = prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE
            bridge.pickFiles(mimes, multiple) { uris ->
                result.complete(
                    when {
                        uris.isEmpty() -> prompt.dismiss()
                        multiple -> prompt.confirm(context, uris.toTypedArray())
                        else -> prompt.confirm(context, uris.first())
                    }
                )
            }
            return result
        }

        // window.open() from a click: allow, like desktop Chrome does for user gestures.
        override fun onPopupPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.PopupPrompt,
        ): GeckoResult<PromptResponse>? = GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))

        override fun onBeforeUnloadPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.BeforeUnloadPrompt,
        ): GeckoResult<PromptResponse>? {
            val result = GeckoResult<PromptResponse>()
            show(DialogRequest.Confirm("Leave site?", "Changes you made may not be saved.", "Leave", "Stay") { ok ->
                result.complete(prompt.confirm(allowOrDeny(ok)))
            })
            return result
        }

        override fun onRepostConfirmPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.RepostConfirmPrompt,
        ): GeckoResult<PromptResponse>? {
            val result = GeckoResult<PromptResponse>()
            show(DialogRequest.Confirm("Resend form?", "This page needs data you entered earlier.", "Resend", "Cancel") { ok ->
                result.complete(prompt.confirm(allowOrDeny(ok)))
            })
            return result
        }
    }

    val permissionDelegate: PermissionDelegate = object : PermissionDelegate {
        override fun onAndroidPermissionsRequest(
            session: GeckoSession,
            permissions: Array<out String>?,
            callback: PermissionDelegate.Callback,
        ) {
            val bridge = bridge
            if (permissions.isNullOrEmpty() || bridge == null) {
                callback.reject(); return
            }
            bridge.requestAndroidPermissions(arrayOf(*permissions)) { granted ->
                if (granted) callback.grant() else callback.reject()
            }
        }

        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: PermissionDelegate.ContentPermission,
        ): GeckoResult<Int>? {
            val what = when (perm.permission) {
                PermissionDelegate.PERMISSION_GEOLOCATION -> "know your location"
                PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> "show notifications"
                PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> "store data on this device"
                PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> "play protected content"
                PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
                PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE ->
                    return GeckoResult.fromValue(PermissionDelegate.ContentPermission.VALUE_ALLOW)
                else -> "use a device feature"
            }
            val result = GeckoResult<Int>()
            val host = Urls.host(perm.uri)
            show(DialogRequest.Confirm(host, "$host wants to $what.", "Allow", "Block") { ok ->
                result.complete(
                    if (ok) PermissionDelegate.ContentPermission.VALUE_ALLOW
                    else PermissionDelegate.ContentPermission.VALUE_DENY
                )
            })
            return result
        }

        override fun onMediaPermissionRequest(
            session: GeckoSession,
            uri: String,
            video: Array<out PermissionDelegate.MediaSource>?,
            audio: Array<out PermissionDelegate.MediaSource>?,
            callback: PermissionDelegate.MediaCallback,
        ) {
            val wants = listOfNotNull(
                if (!video.isNullOrEmpty()) "camera" else null,
                if (!audio.isNullOrEmpty()) "microphone" else null,
            ).joinToString(" and ")
            val host = Urls.host(uri)
            show(DialogRequest.Confirm(host, "$host wants to use your $wants.", "Allow", "Block") { ok ->
                if (ok) callback.grant(video?.firstOrNull(), audio?.firstOrNull()) else callback.reject()
            })
        }
    }
}
