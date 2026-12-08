package dev.deskbrowser.desktop

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.deskbrowser.desktop.core.Keysyms
import dev.deskbrowser.desktop.core.RfbClient
import kotlin.math.max
import kotlin.math.roundToInt

class DesktopActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private var desktop: DesktopView? = null
    private var overlay: View? = null
    private var keyBar: LinearLayout? = null
    private var keyboardButton: ImageView? = null

    @Volatile private var client: RfbClient? = null
    private var started = false
    private var connecting = false
    private var pendingUrl: String? = null
    private var imeVisible = false

    /** View pixels per desktop pixel, and Chromium's own scale. */
    private var fbScale = 1f
    private var chromeScale = 1f

    private var ctrlOn = false
    private var altOn = false
    private var ctrlKey: TextView? = null
    private var altKey: TextView? = null

    private val clipboard by lazy { getSystemService(ClipboardManager::class.java) }
    private var lastClipFromDesktop: String? = null

    private val stoppedReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = finishAndRemoveTask()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        hideSystemBars()
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets -> onInsets(insets); insets }
        registerReceiver(stoppedReceiver, IntentFilter(ChromeService.ACTION_STOPPED))
        pendingUrl = intent?.dataString

        if (Installer(this).isInstalled()) showDesktop() else showSetup()
    }

    override fun onDestroy() {
        unregisterReceiver(stoppedReceiver)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val url = intent.dataString ?: return
        if (Engine.isRunning) Engine.openUrl(this, url) else pendingUrl = url
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
            offerPhoneClipboard()
        }
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    // ============================================================== first run

    private fun showSetup() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            // So downloads land in the phone's Download folder.
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32f).toInt(), 0, dp(32f).toInt(), 0)
        }
        val title = TextView(this).apply {
            text = "Desktop Chrome"
            setTextColor(Color.WHITE)
            textSize = 26f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        val sub = TextView(this).apply {
            text = "Getting the browser ready. This happens once and takes a few minutes."
            setTextColor(0xFFBDC1C6.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(8f).toInt(), 0, dp(28f).toInt())
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            isIndeterminate = false
        }
        val status = TextView(this).apply {
            setTextColor(0xFFE8EAED.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(12f).toInt(), 0, 0)
            text = "Starting download…"
        }
        val retry = Button(this).apply {
            text = "Try again"
            visibility = View.GONE
        }
        box.addView(title)
        box.addView(sub)
        box.addView(bar, LinearLayout.LayoutParams(dp(280f).toInt(), dp(8f).toInt()))
        box.addView(status)
        box.addView(retry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(20f).toInt()
        })
        root.removeAllViews()
        root.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        fun run() {
            retry.visibility = View.GONE
            Thread {
                try {
                    Installer(this).install { f, label ->
                        main.post { bar.progress = (f * 1000).toInt(); status.text = label }
                    }
                    main.post {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        showDesktop()
                    }
                } catch (e: Exception) {
                    main.post {
                        status.text = e.message ?: "Something went wrong."
                        retry.visibility = View.VISIBLE
                    }
                }
            }.start()
        }
        retry.setOnClickListener { run() }
        run()
    }

    // ============================================================== desktop

    private fun computeScales() {
        val density = resources.displayMetrics.density
        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        // Physical pixels per CSS pixel: small enough that sites get their desktop layout.
        val css = max(1f, density * if (tablet) 0.85f else 0.7f)
        fbScale = max(1f, css / 1.5f)
        chromeScale = css / fbScale
    }

    private fun showDesktop() {
        computeScales()
        root.removeAllViews()
        val view = DesktopView(this).apply {
            wheelStep = 53f * chromeScale * fbScale
            keySink = { sendKey(it) }
            onFirstPicture = { main.post { hideOverlay() } }
        }
        desktop = view
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(buildKeyBar())
        root.addView(buildControls())
        setTouchpad(prefs.getBoolean("touchpad", false), hint = false)
        showOverlay("Starting Chrome…", busy = true)
        view.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            if (r - l != orr - ol || b - t != ob - ot) onDesktopResized()
        }
        view.post { launch() }
        if (!hasStorage()) {
            // For downloads to the phone and uploads from it.
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }
        view.requestFocus()
    }

    private fun hasStorage() =
        checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        // Granted while the browser runs: restart it so it can see the phone's files.
        if (requestCode == 2 && results.firstOrNull() == PackageManager.PERMISSION_GRANTED && started) restartBrowser()
    }

    private fun restartBrowser() {
        client?.let { desktop?.client = null; client = null; it.close() }
        Engine.stop()
        desktop?.resetPicture()
        showOverlay("Starting Chrome…", busy = true)
        started = false
        launch()
    }

    private fun desktopSize(): Pair<Int, Int> {
        val v = desktop ?: return 1280 to 720
        val w = (v.width / fbScale).roundToInt() and 1.inv()
        val h = (v.height / fbScale).roundToInt() and 1.inv()
        return max(w, 320) to max(h, 240)
    }

    private fun launch() {
        if (started) return
        started = true
        ChromeService.start(this)
        val (w, h) = desktopSize()
        val url = pendingUrl
        pendingUrl = null
        Thread {
            try {
                Engine.start(this, w, h, chromeScale, url)
            } catch (e: Exception) {
                main.post { showError() }
                return@Thread
            }
            connect()
        }.start()
    }

    private fun connect() {
        if (connecting) return
        connecting = true
        Thread {
            try {
                if (!Engine.isRunning) {
                    val (w, h) = desktopSize()
                    Engine.start(this, w, h, chromeScale, null)
                }
                val sock = Engine.connect(this, 120_000)
                val c = RfbClient(rfbListener)
                c.open(sock.inputStream, sock.outputStream, sock)
                client = c
                main.post {
                    desktop?.client = c
                    onDesktopResized()
                    offerPhoneClipboard()
                }
            } catch (e: Exception) {
                main.post { showError() }
            } finally {
                connecting = false
            }
        }.start()
    }

    private val rfbListener = object : RfbClient.Listener {
        override fun onResize(width: Int, height: Int) {
            desktop?.framebufferResized()
        }

        override fun onUpdate(x: Int, y: Int, w: Int, h: Int) {
            desktop?.framebufferUpdated(x, y, w, h)
        }

        override fun onClipboard(text: String) {
            main.post {
                lastClipFromDesktop = text
                try { clipboard.setPrimaryClip(ClipData.newPlainText("Copied", text)) } catch (_: Exception) {}
            }
        }

        override fun onClosed(error: Throwable?) {
            main.post {
                if (desktop?.client != null) desktop?.client = null
                client = null
                // Still on screen: the browser restarted or the link dropped. Reconnect.
                if (!isFinishing && hasWindowFocus()) main.postDelayed({ if (client == null) connect() }, 800)
            }
        }
    }

    private val resizeTask = Runnable {
        val c = client ?: return@Runnable
        val (w, h) = desktopSize()
        if (c.width != w || c.height != h) c.requestSize(w, h)
    }

    private fun onDesktopResized() {
        main.removeCallbacks(resizeTask)
        main.postDelayed(resizeTask, 300)
    }

    override fun onStart() {
        super.onStart()
        if (started && client == null && desktop != null) connect()
    }

    override fun onStop() {
        super.onStop()
        // Not visible: stop receiving pictures (saves battery). The browser keeps running.
        client?.let { desktop?.client = null; client = null; it.close() }
    }

    @Deprecated("Back = browser back")
    override fun onBackPressed() {
        if (desktop == null) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
            return
        }
        val c = client ?: return
        c.key(Keysyms.ALT_L, true)
        c.keyPress(Keysyms.LEFT)
        c.key(Keysyms.ALT_L, false)
    }

    // ============================================================== overlays

    private fun showOverlay(message: String, busy: Boolean, action: Pair<String, () -> Unit>? = null) {
        overlay?.let { root.removeView(it) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF202124.toInt())
            isClickable = true
        }
        if (busy) box.addView(ProgressBar(this).apply { isIndeterminate = true })
        box.addView(TextView(this).apply {
            text = message
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(24f).toInt(), dp(16f).toInt(), dp(24f).toInt(), 0)
        })
        if (action != null) {
            box.addView(Button(this).apply {
                text = action.first
                setOnClickListener { action.second() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16f).toInt()
            })
        }
        overlay = box
        root.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun hideOverlay() {
        val o = overlay ?: return
        overlay = null
        o.animate().alpha(0f).setDuration(200).withEndAction { root.removeView(o) }.start()
    }

    private fun showError() {
        val details = Engine.logTail(this, 12)
        showOverlay(
            "Chrome couldn't start." + if (details.isNotBlank()) "\n\n$details" else "",
            busy = false,
            action = "Try again" to {
                restartBrowser()
            },
        )
    }

    // ============================================================== keyboard

    private val prefs by lazy { getSharedPreferences("desk", MODE_PRIVATE) }
    private var modeButton: ImageView? = null

    /**
     * Two small floating buttons (touch/touchpad mode, keyboard) in one pill. Drag the
     * pill to move it anywhere, so it never covers what you need to tap.
     */
    private fun buildControls(): View {
        val size = dp(42f).toInt()
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(21f)
                setColor(0xB3202124.toInt())
            }
            elevation = dp(4f)
        }
        fun button(icon: Int, label: String, onTap: () -> Unit) = ImageView(this).apply {
            setImageResource(icon)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = label
            pill.addView(this, LinearLayout.LayoutParams(size, size))
            dragToMove(this, pill, onTap)
        }
        modeButton = button(R.drawable.ic_touch, "Touch or touchpad") { setTouchpad(!(desktop?.touchpad ?: false), hint = true) }
        keyboardButton = button(R.drawable.ic_keyboard, "Keyboard") { toggleKeyboard() }
        pill.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START,
        )
        pill.alpha = 0.85f
        root.post { placeControls(pill) }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeControls(pill) }
        controls = pill
        return pill
    }

    private var controls: View? = null
    private var controlsLift = 0f

    private fun placeControls(pill: View) {
        val maxX = (root.width - pill.width).coerceAtLeast(0).toFloat()
        val maxY = (root.height - pill.height).coerceAtLeast(0).toFloat()
        pill.translationX = prefs.getFloat("controls_x", 1f) * maxX
        val y = prefs.getFloat("controls_y", 0.92f) * maxY
        // Keep it above the on-screen keyboard.
        pill.translationY = minOf(y, (maxY - controlsLift).coerceAtLeast(0f))
    }

    private fun dragToMove(handle: View, pill: View, onTap: () -> Unit) {
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0f; var startY = 0f; var baseX = 0f; var baseY = 0f; var dragging = false
        handle.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX; startY = e.rawY; baseX = pill.translationX; baseY = pill.translationY
                    dragging = false
                    pill.animate().alpha(1f).setDuration(100).start()
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - startX; val dy = e.rawY - startY
                    if (!dragging && kotlin.math.hypot(dx, dy) > slop) dragging = true
                    if (dragging) {
                        pill.translationX = (baseX + dx).coerceIn(0f, (root.width - pill.width).toFloat())
                        pill.translationY = (baseY + dy).coerceIn(0f, (root.height - pill.height).toFloat())
                    }
                }
                android.view.MotionEvent.ACTION_UP -> {
                    pill.animate().alpha(0.85f).setDuration(200).start()
                    if (dragging) {
                        val maxX = (root.width - pill.width).coerceAtLeast(1)
                        val maxY = (root.height - pill.height).coerceAtLeast(1)
                        prefs.edit()
                            .putFloat("controls_x", pill.translationX / maxX)
                            .putFloat("controls_y", pill.translationY / maxY)
                            .apply()
                    } else {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        onTap()
                    }
                }
                android.view.MotionEvent.ACTION_CANCEL -> pill.animate().alpha(0.85f).setDuration(200).start()
            }
            true
        }
    }

    private fun setTouchpad(on: Boolean, hint: Boolean) {
        desktop?.touchpad = on
        prefs.edit().putBoolean("touchpad", on).apply()
        modeButton?.setImageResource(if (on) R.drawable.ic_touchpad else R.drawable.ic_touch)
        if (hint) {
            android.widget.Toast.makeText(
                this,
                if (on) "Touchpad: move a finger to move the pointer, tap to click, two fingers to scroll or right-click"
                else "Touch: tap where you want to click",
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun toggleKeyboard() {
        val v = desktop ?: return
        val imm = getSystemService(InputMethodManager::class.java)
        if (imeVisible) {
            imm.hideSoftInputFromWindow(v.windowToken, 0)
        } else {
            v.requestFocus()
            imm.restartInput(v)
            imm.showSoftInput(v, InputMethodManager.SHOW_FORCED)
        }
    }

    private fun buildKeyBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF2D2E31.toInt())
            visibility = View.GONE
            gravity = Gravity.CENTER_VERTICAL
        }
        fun key(label: String, onTap: (TextView) -> Unit): TextView = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setOnClickListener { onTap(this) }
            bar.addView(this, LinearLayout.LayoutParams(0, dp(40f).toInt(), 1f))
        }
        key("Esc") { sendKey(Keysyms.ESCAPE) }
        key("Tab") { sendKey(Keysyms.TAB) }
        ctrlKey = key("Ctrl") { ctrlOn = !ctrlOn; updateModifiers() }
        altKey = key("Alt") { altOn = !altOn; updateModifiers() }
        key("←") { sendKey(Keysyms.LEFT) }
        key("↑") { sendKey(Keysyms.UP) }
        key("↓") { sendKey(Keysyms.DOWN) }
        key("→") { sendKey(Keysyms.RIGHT) }
        key("Paste") {
            offerPhoneClipboard()
            main.postDelayed({
                val c = client ?: return@postDelayed
                c.key(Keysyms.CONTROL_L, true); c.keyPress('v'.code); c.key(Keysyms.CONTROL_L, false)
            }, 150)
        }
        bar.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40f).toInt(), Gravity.BOTTOM)
        keyBar = bar
        return bar
    }

    private fun updateModifiers() {
        ctrlKey?.setBackgroundColor(if (ctrlOn) 0xFF8AB4F8.toInt() else Color.TRANSPARENT)
        ctrlKey?.setTextColor(if (ctrlOn) Color.BLACK else Color.WHITE)
        altKey?.setBackgroundColor(if (altOn) 0xFF8AB4F8.toInt() else Color.TRANSPARENT)
        altKey?.setTextColor(if (altOn) Color.BLACK else Color.WHITE)
    }

    /** Sends a key, holding Ctrl/Alt if they're switched on in the key bar (once). */
    private fun sendKey(keysym: Int) {
        val c = client ?: return
        val ctrl = ctrlOn; val alt = altOn
        if (ctrl) c.key(Keysyms.CONTROL_L, true)
        if (alt) c.key(Keysyms.ALT_L, true)
        // With Ctrl held, letters go as lower case so Ctrl+C etc. are what they look like.
        val sym = if ((ctrl || alt) && keysym in 'A'.code..'Z'.code) keysym + 32 else keysym
        c.keyPress(sym)
        if (alt) c.key(Keysyms.ALT_L, false)
        if (ctrl) c.key(Keysyms.CONTROL_L, false)
        if (ctrl || alt) {
            ctrlOn = false; altOn = false
            updateModifiers()
        }
    }

    private fun onInsets(insets: WindowInsetsCompat) {
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        val visible = insets.isVisible(WindowInsetsCompat.Type.ime()) && ime > 0
        imeVisible = visible
        val barH = dp(40f).toInt()
        keyBar?.apply {
            visibility = if (visible) View.VISIBLE else View.GONE
            translationY = -ime.toFloat()
        }
        controlsLift = if (visible) (ime + barH).toFloat() else 0f
        controls?.let { placeControls(it) }
        desktop?.setKeyboardInset(if (visible) ime + barH else 0)
    }

    // Hardware keyboards: pass keys straight through.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val c = client
        val code = event.keyCode
        if (c == null || desktop == null || event.deviceId == android.view.KeyCharacterMap.VIRTUAL_KEYBOARD ||
            code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_VOLUME_UP ||
            code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE ||
            event.device?.isVirtual == true
        ) {
            return super.dispatchKeyEvent(event)
        }
        val down = when (event.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            else -> return super.dispatchKeyEvent(event)
        }
        var sym = Keysyms.forAndroidKey(code)
        if (sym == 0) {
            val ch = if (event.isCtrlPressed || event.isAltPressed) {
                event.getUnicodeChar(event.metaState and KeyEvent.META_SHIFT_MASK)
            } else event.unicodeChar
            if (ch != 0) sym = Keysyms.forChar(ch)
        }
        if (sym == 0) return super.dispatchKeyEvent(event)
        c.key(sym, down)
        return true
    }

    // ============================================================== clipboard

    /** Makes the phone's clipboard the desktop's, so Ctrl+V pastes it. */
    private fun offerPhoneClipboard() {
        val c = client ?: return
        val text = try {
            clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (_: Exception) { null } ?: return
        if (text.isEmpty() || text == lastClipFromDesktop) return
        c.clipboard(text)
    }
}
