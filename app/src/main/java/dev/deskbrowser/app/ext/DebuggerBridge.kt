package dev.deskbrowser.app.ext

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import dev.deskbrowser.app.BrowserState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import java.io.ByteArrayOutputStream

/**
 * The app half of the chrome.debugger compatibility layer.
 *
 * Converted Chrome extensions call chrome.debugger (our JS shim), which sends the parts
 * that need the real page surface here, via the built-in bridge extension:
 *  - "screenshot": pixels of the visible tab
 *  - "mouse":      real touch / hover events at a point
 *  - "key":        real key presses (Enter, Backspace, arrows, Ctrl+A, …)
 * Input made this way is trusted by web pages, like a person's.
 *
 * Only extensions whose Chrome manifest asked for the "debugger" permission may use it.
 */
class DebuggerBridge(
    private val browser: BrowserState,
    private val isAllowed: (String) -> Boolean,
) : WebExtension.MessageDelegate {

    private val scope = CoroutineScope(Dispatchers.Main)
    private var downTime = 0L
    private var pressed = false

    override fun onMessage(
        nativeApp: String,
        message: Any,
        sender: WebExtension.MessageSender,
    ): GeckoResult<Any>? {
        val msg = message as? JSONObject ?: return GeckoResult.fromException<Any>(IllegalArgumentException("bad message"))
        val from = msg.optString("sender")
        if (!isAllowed(from)) {
            return GeckoResult.fromException<Any>(SecurityException("$from has no debugger permission"))
        }
        return try {
            when (msg.optString("cmd")) {
                "screenshot" -> screenshot(msg)
                "mouse" -> GeckoResult.fromValue<Any>(mouse(msg))
                "key" -> GeckoResult.fromValue<Any>(key(msg))
                "viewport" -> GeckoResult.fromValue<Any>(viewport())
                else -> GeckoResult.fromException<Any>(IllegalArgumentException("unknown command"))
            }
        } catch (e: Exception) {
            GeckoResult.fromException<Any>(e)
        }
    }

    private fun view() = browser.geckoView ?: throw IllegalStateException("No page is shown")

    private fun viewport(): JSONObject {
        val v = view()
        return JSONObject().put("width", v.width).put("height", v.height)
    }

    // ---------------------------------------------------------- screenshot

    private fun screenshot(msg: JSONObject): GeckoResult<Any> {
        val result = GeckoResult<Any>()
        val width = msg.optInt("width", 0)
        val height = msg.optInt("height", 0)
        val jpeg = msg.optString("format") == "jpeg" || msg.optString("format") == "webp"
        val quality = msg.optInt("quality", 80).coerceIn(1, 100)
        view().capturePixels().accept({ bitmap ->
            if (bitmap == null) {
                result.completeExceptionally(IllegalStateException("Nothing to capture"))
                return@accept
            }
            scope.launch {
                val data = withContext(Dispatchers.Default) {
                    // Scale to the page's CSS viewport size, so screenshot pixels = CSS pixels,
                    // which is what callers use for click coordinates.
                    val scaled = if (width > 0 && height > 0 && (width != bitmap.width || height != bitmap.height)) {
                        Bitmap.createScaledBitmap(bitmap, width, height, true)
                    } else bitmap
                    val out = ByteArrayOutputStream()
                    scaled.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, quality, out)
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                }
                result.complete(JSONObject().put("data", data))
            }
        }, { e -> result.completeExceptionally(e ?: IllegalStateException("Capture failed")) })
        return result
    }

    // --------------------------------------------------------------- mouse

    /** x/y arrive as fractions (0..1) of the visible page area. */
    private fun mouse(msg: JSONObject): JSONObject {
        val v = view()
        val x = (msg.optDouble("fx", 0.0) * v.width).toFloat().coerceIn(0f, (v.width - 1).toFloat())
        val y = (msg.optDouble("fy", 0.0) * v.height).toFloat().coerceIn(0f, (v.height - 1).toFloat())
        val now = SystemClock.uptimeMillis()
        when (msg.optString("action")) {
            "down" -> {
                downTime = now
                pressed = true
                touch(MotionEvent.ACTION_DOWN, x, y, now)
            }
            "up" -> {
                if (!pressed) {
                    downTime = now
                    touch(MotionEvent.ACTION_DOWN, x, y, now)
                }
                pressed = false
                touch(MotionEvent.ACTION_UP, x, y, now)
            }
            "move" -> {
                if (pressed) {
                    touch(MotionEvent.ACTION_MOVE, x, y, now)
                } else {
                    val ev = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, x, y, 0)
                    ev.source = InputDevice.SOURCE_MOUSE
                    v.dispatchGenericMotionEvent(ev)
                    ev.recycle()
                }
            }
        }
        return JSONObject().put("ok", true)
    }

    private fun touch(action: Int, x: Float, y: Float, now: Long) {
        val ev = MotionEvent.obtain(downTime, now, action, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        view().dispatchTouchEvent(ev)
        ev.recycle()
    }

    // ----------------------------------------------------------------- keys

    private fun key(msg: JSONObject): JSONObject {
        val v = view()
        val code = keyCode(msg.optString("key"), msg.optString("code"))
            ?: return JSONObject().put("ok", false)
        val mods = msg.optInt("modifiers", 0)
        var meta = 0
        if (mods and 1 != 0) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        if (mods and 2 != 0) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        if (mods and 4 != 0) meta = meta or KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
        if (mods and 8 != 0) meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val now = SystemClock.uptimeMillis()
        if (!v.hasFocus()) v.requestFocus()
        val actions = when (msg.optString("action")) {
            "down" -> listOf(KeyEvent.ACTION_DOWN)
            "up" -> listOf(KeyEvent.ACTION_UP)
            else -> listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)
        }
        for (a in actions) {
            v.dispatchKeyEvent(
                KeyEvent(now, now, a, code, 0, meta, KeyEvent.KEYCODE_UNKNOWN, 0, 0, InputDevice.SOURCE_KEYBOARD)
            )
        }
        return JSONObject().put("ok", true)
    }

    private fun keyCode(key: String, code: String): Int? {
        named[key]?.let { return it }
        if (key.length == 1) {
            val c = key[0].lowercaseChar()
            if (c in 'a'..'z') return KeyEvent.KEYCODE_A + (c - 'a')
            if (c in '0'..'9') return KeyEvent.KEYCODE_0 + (c - '0')
        }
        if (code.startsWith("Key") && code.length == 4) return KeyEvent.KEYCODE_A + (code[3].lowercaseChar() - 'a')
        if (code.startsWith("Digit") && code.length == 6) return KeyEvent.KEYCODE_0 + (code[5] - '0')
        return null
    }

    private val named = mapOf(
        "Enter" to KeyEvent.KEYCODE_ENTER,
        "Backspace" to KeyEvent.KEYCODE_DEL,
        "Delete" to KeyEvent.KEYCODE_FORWARD_DEL,
        "Tab" to KeyEvent.KEYCODE_TAB,
        "Escape" to KeyEvent.KEYCODE_ESCAPE,
        "ArrowUp" to KeyEvent.KEYCODE_DPAD_UP,
        "ArrowDown" to KeyEvent.KEYCODE_DPAD_DOWN,
        "ArrowLeft" to KeyEvent.KEYCODE_DPAD_LEFT,
        "ArrowRight" to KeyEvent.KEYCODE_DPAD_RIGHT,
        "Home" to KeyEvent.KEYCODE_MOVE_HOME,
        "End" to KeyEvent.KEYCODE_MOVE_END,
        "PageUp" to KeyEvent.KEYCODE_PAGE_UP,
        "PageDown" to KeyEvent.KEYCODE_PAGE_DOWN,
        " " to KeyEvent.KEYCODE_SPACE,
        "Space" to KeyEvent.KEYCODE_SPACE,
        "Insert" to KeyEvent.KEYCODE_INSERT,
        "F1" to KeyEvent.KEYCODE_F1, "F2" to KeyEvent.KEYCODE_F2, "F3" to KeyEvent.KEYCODE_F3,
        "F4" to KeyEvent.KEYCODE_F4, "F5" to KeyEvent.KEYCODE_F5, "F6" to KeyEvent.KEYCODE_F6,
        "F7" to KeyEvent.KEYCODE_F7, "F8" to KeyEvent.KEYCODE_F8, "F9" to KeyEvent.KEYCODE_F9,
        "F10" to KeyEvent.KEYCODE_F10, "F11" to KeyEvent.KEYCODE_F11, "F12" to KeyEvent.KEYCODE_F12,
    )
}
