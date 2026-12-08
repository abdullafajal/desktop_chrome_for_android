package dev.deskbrowser.desktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.text.InputType
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import dev.deskbrowser.desktop.core.Keysyms
import dev.deskbrowser.desktop.core.RfbClient
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Shows the desktop and turns touch into mouse input:
 *  tap = click · long press = right click · drag = scroll (with fling)
 *  double-tap and drag = drag / select text · pinch = zoom (Ctrl + wheel).
 * A real mouse or keyboard plugged into the phone works directly.
 */
class DesktopView(context: Context) : View(context) {

    var client: RfbClient? = null
        set(value) {
            field = value
            stopFling()
        }

    /** Fired when the first real picture (more than a blank screen) arrives. */
    var onFirstPicture: (() -> Unit)? = null

    /** Wheel step in view pixels: how far a finger moves for one wheel click. */
    var wheelStep = 80f

    /** Typed text and keys (so the activity can add sticky Ctrl/Alt). */
    var keySink: ((keysym: Int) -> Unit)? = null

    private var bitmap: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var fbSx = 1f
    private var fbSy = 1f
    private var panY = 0f
    private var keyboardInset = 0
    private var sawPicture = false

    // ------------------------------------------------------------ picture

    private val dirtyLock = Any()
    private var dirtyX0 = Int.MAX_VALUE
    private var dirtyY0 = Int.MAX_VALUE
    private var dirtyX1 = 0
    private var dirtyY1 = 0
    private var framePosted = false
    private var needsFullCopy = false

    /** Called from the VNC reader thread. */
    fun framebufferResized() {
        synchronized(dirtyLock) {
            needsFullCopy = true
            postFrameLocked()
        }
    }

    /** Called from the VNC reader thread. */
    fun framebufferUpdated(x: Int, y: Int, w: Int, h: Int) {
        synchronized(dirtyLock) {
            dirtyX0 = min(dirtyX0, x); dirtyY0 = min(dirtyY0, y)
            dirtyX1 = max(dirtyX1, x + w); dirtyY1 = max(dirtyY1, y + h)
            postFrameLocked()
        }
    }

    private fun postFrameLocked() {
        if (framePosted) return
        framePosted = true
        postOnAnimation { copyFrame() }
    }

    private fun copyFrame() {
        val c = client
        synchronized(dirtyLock) {
            dirtyX0 = Int.MAX_VALUE; dirtyY0 = Int.MAX_VALUE; dirtyX1 = 0; dirtyY1 = 0
            needsFullCopy = false
            framePosted = false
        }
        if (c == null) return
        synchronized(c.lock) {
            val w = c.width; val h = c.height
            if (w <= 0 || h <= 0 || c.pixels.size < w * h * 4) return
            var bmp = bitmap
            if (bmp == null || bmp.width != w || bmp.height != h) {
                bmp?.recycle()
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bitmap = bmp
            }
            // The framebuffer is already in the bitmap's memory layout: one fast copy.
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(c.pixels, 0, w * h * 4))
            if (!sawPicture && looksLikeAPage(c.pixels, w, h)) {
                sawPicture = true
                onFirstPicture?.invoke()
            }
        }
        invalidate()
    }

    /** The browser window has many colours; an empty X screen has one or two. */
    private fun looksLikeAPage(px: ByteArray, w: Int, h: Int): Boolean {
        val seen = HashSet<Int>()
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val i = (y * w + x) * 4
                seen += ((px[i].toInt() and 0xFF) shl 16) or ((px[i + 1].toInt() and 0xFF) shl 8) or (px[i + 2].toInt() and 0xFF)
                if (seen.size > 12) return true
                x += 37
            }
            y += 23
        }
        return false
    }

    fun resetPicture() {
        sawPicture = false
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val bmp = bitmap ?: return
        // The desktop is sized to the view, so this fills the screen (no bars).
        fbSx = width.toFloat() / bmp.width
        fbSy = height.toFloat() / bmp.height
        canvas.save()
        canvas.translate(0f, -panY)
        canvas.scale(fbSx, fbSy)
        canvas.drawBitmap(bmp, 0f, 0f, paint)
        canvas.restore()
    }

    /** Space the on-screen keyboard covers; the picture moves up to keep the touched spot visible. */
    fun setKeyboardInset(px: Int) {
        if (px == keyboardInset) return
        keyboardInset = px
        updatePan()
    }

    private var focusY = 0f

    private fun updatePan() {
        val visible = height - keyboardInset
        panY = if (keyboardInset <= 0) 0f else (focusY + 48 * resources.displayMetrics.density - visible).coerceIn(0f, keyboardInset.toFloat())
        invalidate()
    }

    private fun fbX(x: Float) = (x / fbSx).toInt()
    private fun fbY(y: Float) = ((y + panY) / fbSy).toInt()

    // ------------------------------------------------------------ touch

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat()
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()

    private enum class Mode { NONE, PENDING, SCROLL, DRAG, PINCH, DONE }

    private var mode = Mode.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var scrollAccX = 0f
    private var scrollAccY = 0f
    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var velocity: VelocityTracker? = null

    private val longPress = Runnable {
        if (mode == Mode.PENDING) {
            mode = Mode.DONE
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            click(downX, downY, RIGHT)
        }
    }

    private var pinchAcc = 1f
    private var pinchZoomed = false

    // Two-finger tap (right click): where the fingers started and how far they went.
    private var twoStart = 0L
    private var twoMoved = false
    private val twoStartX = FloatArray(2)
    private val twoStartY = FloatArray(2)

    private fun startTwoFingers(e: MotionEvent) {
        twoStart = e.eventTime
        twoMoved = false
        for (i in 0 until 2) {
            twoStartX[i] = e.getX(min(i, e.pointerCount - 1))
            twoStartY[i] = e.getY(min(i, e.pointerCount - 1))
        }
    }

    private fun trackTwoFingers(e: MotionEvent) {
        for (i in 0 until min(2, e.pointerCount)) {
            if (hypot(e.getX(i) - twoStartX[i], e.getY(i) - twoStartY[i]) > slop) twoMoved = true
        }
    }

    private fun isTwoFingerTap(e: MotionEvent) = !twoMoved && e.eventTime - twoStart < 400

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            pinchAcc *= d.scaleFactor
            val c = client ?: return true
            while (pinchAcc > 1.2f || pinchAcc < 1 / 1.2f) {
                pinchZoomed = true
                val zoomIn = pinchAcc > 1
                pinchAcc = if (zoomIn) pinchAcc / 1.2f else pinchAcc * 1.2f
                c.pointer(fbX(d.focusX), fbY(d.focusY), 0)
                c.key(Keysyms.CONTROL_L, true)
                wheel(c, fbX(d.focusX), fbY(d.focusY), if (zoomIn) WHEEL_UP else WHEEL_DOWN)
                c.key(Keysyms.CONTROL_L, false)
            }
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return mouseEvent(e)
        val c = client ?: return true
        if (touchpad) return touchpadEvent(c, e)
        scaleDetector.onTouchEvent(e)
        if (velocity == null) velocity = VelocityTracker.obtain()
        velocity?.addMovement(e)

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopFling()
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                scrollAccX = 0f; scrollAccY = 0f
                val now = e.eventTime
                if (now - lastTapTime < DOUBLE_TAP_MS && hypot(e.x - lastTapX, e.y - lastTapY) < doubleTapSlop) {
                    // Second press of a double tap: hold the button and follow the finger.
                    mode = Mode.DRAG
                    c.pointer(fbX(e.x), fbY(e.y), LEFT)
                } else {
                    mode = Mode.PENDING
                    c.pointer(fbX(e.x), fbY(e.y), 0) // hover, so menus and tooltips react
                    postDelayed(longPress, longPressMs)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress)
                if (mode == Mode.DRAG) c.pointer(fbX(lastX), fbY(lastY), 0)
                if (mode != Mode.PINCH) {
                    startTwoFingers(e)
                    pinchZoomed = false
                } else if (e.pointerCount > 2) twoMoved = true // three fingers: not a tap
                mode = Mode.PINCH
                pinchAcc = 1f
            }
            MotionEvent.ACTION_MOVE -> {
                val x = e.x; val y = e.y
                when (mode) {
                    Mode.PENDING -> if (hypot(x - downX, y - downY) > slop) {
                        removeCallbacks(longPress)
                        mode = Mode.SCROLL
                    }
                    Mode.SCROLL -> scrollBy(c, lastX - x, lastY - y)
                    Mode.DRAG -> c.pointer(fbX(x), fbY(y), LEFT)
                    Mode.PINCH -> trackTwoFingers(e)
                    else -> Unit
                }
                lastX = x; lastY = y
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                when (mode) {
                    Mode.PENDING -> {
                        click(e.x, e.y, LEFT)
                        lastTapTime = e.eventTime; lastTapX = e.x; lastTapY = e.y
                        focusY = e.y
                    }
                    Mode.DRAG -> {
                        c.pointer(fbX(e.x), fbY(e.y), 0)
                        lastTapTime = 0
                    }
                    Mode.SCROLL -> {
                        velocity?.computeCurrentVelocity(1000)
                        startFling(velocity?.xVelocity ?: 0f, velocity?.yVelocity ?: 0f)
                    }
                    Mode.PINCH -> if (!pinchZoomed && isTwoFingerTap(e)) {
                        // Two-finger tap: right click between the fingers.
                        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        click((twoStartX[0] + twoStartX[1]) / 2, (twoStartY[0] + twoStartY[1]) / 2, RIGHT)
                    }
                    else -> Unit
                }
                mode = Mode.NONE
                velocity?.recycle(); velocity = null
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (mode == Mode.DRAG) c.pointer(fbX(lastX), fbY(lastY), 0)
                mode = Mode.NONE
                velocity?.recycle(); velocity = null
            }
        }
        return true
    }

    private fun click(x: Float, y: Float, button: Int) {
        val c = client ?: return
        val fx = fbX(x); val fy = fbY(y)
        cursorX = fx.toFloat(); cursorY = fy.toFloat()
        c.pointer(fx, fy, 0)
        c.pointer(fx, fy, button)
        c.pointer(fx, fy, 0)
    }

    /** dx/dy: how far the content should move, in view pixels (positive = towards the end). */
    private fun scrollBy(c: RfbClient, dx: Float, dy: Float) {
        scrollAccX += dx; scrollAccY += dy
        val fx = fbX(downX); val fy = fbY(downY)
        while (scrollAccY >= wheelStep) { wheel(c, fx, fy, WHEEL_DOWN); scrollAccY -= wheelStep }
        while (scrollAccY <= -wheelStep) { wheel(c, fx, fy, WHEEL_UP); scrollAccY += wheelStep }
        while (scrollAccX >= wheelStep) { wheel(c, fx, fy, WHEEL_RIGHT); scrollAccX -= wheelStep }
        while (scrollAccX <= -wheelStep) { wheel(c, fx, fy, WHEEL_LEFT); scrollAccX += wheelStep }
    }

    private fun wheel(c: RfbClient, x: Int, y: Int, button: Int) {
        c.pointer(x, y, button)
        c.pointer(x, y, 0)
    }

    // ------------------------------------------------------------ fling

    private var flingVx = 0f
    private var flingVy = 0f
    private var flingLast = 0L
    private var flinging = false

    private val flingFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!flinging) return
            val c = client ?: return stopFling()
            val now = SystemClock.uptimeMillis()
            val dt = (now - flingLast).coerceIn(1, 50) / 1000f
            flingLast = now
            scrollBy(c, -flingVx * dt, -flingVy * dt)
            val decay = Math.pow(0.05, dt.toDouble()).toFloat() // loses 95% of speed per second
            flingVx *= decay; flingVy *= decay
            if (abs(flingVx) < 60 && abs(flingVy) < 60) stopFling()
            else Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun startFling(vx: Float, vy: Float) {
        if (abs(vx) < 400 && abs(vy) < 400) return
        flingVx = if (abs(vx) > abs(vy) * 2) vx else 0f
        flingVy = if (abs(vy) > abs(vx) * 2) vy else if (flingVx == 0f) vy else 0f
        flingLast = SystemClock.uptimeMillis()
        flinging = true
        Choreographer.getInstance().postFrameCallback(flingFrame)
    }

    private fun stopFling() {
        flinging = false
        Choreographer.getInstance().removeFrameCallback(flingFrame)
    }

    // ------------------------------------------------------------ touchpad mode

    /**
     * Touchpad mode, like a laptop trackpad, for precise pointing:
     * move a finger = move the pointer · tap = click · double-tap and drag = drag /
     * select · two-finger tap = right click · two-finger drag = scroll.
     */
    var touchpad = false
        set(value) {
            field = value
            mode = Mode.NONE
            removeCallbacks(longPress)
            if (value) {
                val c = client
                if (c != null && cursorX < 0) { cursorX = c.width / 2f; cursorY = c.height / 2f }
                c?.pointer(cursorX.toInt(), cursorY.toInt(), 0)
            }
        }

    private var cursorX = -1f
    private var cursorY = -1f
    private var tpDownTime = 0L
    private var tpMoved = false
    private var tpFingers = 0

    private fun touchpadEvent(c: RfbClient, e: MotionEvent): Boolean {
        if (cursorX < 0) { cursorX = c.width / 2f; cursorY = c.height / 2f }
        if (velocity == null) velocity = VelocityTracker.obtain()
        velocity?.addMovement(e)
        val n = e.pointerCount
        // Midpoint of the fingers, so a second finger doesn't make the pointer jump.
        var mx = 0f; var my = 0f
        for (i in 0 until n) { if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && i == e.actionIndex) continue; mx += e.getX(i); my += e.getY(i) }
        val live = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) n - 1 else n
        mx /= max(1, live); my /= max(1, live)

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopFling()
                tpDownTime = e.eventTime
                tpMoved = false
                tpFingers = 1
                downX = e.x; downY = e.y; lastX = mx; lastY = my
                scrollAccX = 0f; scrollAccY = 0f
                if (e.eventTime - lastTapTime < DOUBLE_TAP_MS) {
                    mode = Mode.DRAG
                    c.pointer(cursorX.toInt(), cursorY.toInt(), LEFT)
                } else {
                    mode = Mode.PENDING
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (tpFingers < 2) startTwoFingers(e) else if (n > 2) twoMoved = true
                tpFingers = max(tpFingers, n)
                if (mode == Mode.DRAG) c.pointer(cursorX.toInt(), cursorY.toInt(), 0)
                mode = Mode.SCROLL
                lastX = mx; lastY = my
            }
            MotionEvent.ACTION_POINTER_UP -> {
                lastX = mx; lastY = my
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = mx - lastX; val dy = my - lastY
                lastX = mx; lastY = my
                if (!tpMoved && hypot(e.x - downX, e.y - downY) > slop) tpMoved = true
                when (mode) {
                    Mode.PENDING, Mode.DRAG -> if (tpMoved || mode == Mode.DRAG) {
                        // Faster finger = pointer goes further (like a laptop).
                        velocity?.computeCurrentVelocity(1000)
                        val speed = hypot(velocity?.xVelocity ?: 0f, velocity?.yVelocity ?: 0f)
                        val gain = (0.9f + speed / 2500f).coerceAtMost(2.6f)
                        cursorX = (cursorX + dx * gain / fbSx).coerceIn(0f, (c.width - 1).toFloat())
                        cursorY = (cursorY + dy * gain / fbSy).coerceIn(0f, (c.height - 1).toFloat())
                        c.pointer(cursorX.toInt(), cursorY.toInt(), if (mode == Mode.DRAG) LEFT else 0)
                    }
                    Mode.SCROLL -> {
                        trackTwoFingers(e)
                        val fx = cursorX.toInt(); val fy = cursorY.toInt()
                        scrollAccX -= dx; scrollAccY -= dy
                        while (scrollAccY >= wheelStep) { wheel(c, fx, fy, WHEEL_DOWN); scrollAccY -= wheelStep }
                        while (scrollAccY <= -wheelStep) { wheel(c, fx, fy, WHEEL_UP); scrollAccY += wheelStep }
                        while (scrollAccX >= wheelStep) { wheel(c, fx, fy, WHEEL_RIGHT); scrollAccX -= wheelStep }
                        while (scrollAccX <= -wheelStep) { wheel(c, fx, fy, WHEEL_LEFT); scrollAccX += wheelStep }
                    }
                    else -> Unit
                }
            }
            MotionEvent.ACTION_UP -> {
                val quick = e.eventTime - tpDownTime < 250
                when {
                    mode == Mode.DRAG -> { c.pointer(cursorX.toInt(), cursorY.toInt(), 0); lastTapTime = 0 }
                    tpFingers >= 2 && isTwoFingerTap(e) -> {
                        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        clickAtCursor(c, RIGHT)
                    }
                    mode == Mode.PENDING && !tpMoved && quick -> {
                        clickAtCursor(c, LEFT)
                        lastTapTime = e.eventTime
                    }
                    mode == Mode.SCROLL && twoMoved -> {
                        velocity?.computeCurrentVelocity(1000)
                        // Fling scrolls where the pointer is.
                        downX = cursorX * fbSx; downY = cursorY * fbSy - panY
                        startFling(velocity?.xVelocity ?: 0f, velocity?.yVelocity ?: 0f)
                    }
                }
                mode = Mode.NONE
                velocity?.recycle(); velocity = null
            }
            MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.DRAG) c.pointer(cursorX.toInt(), cursorY.toInt(), 0)
                mode = Mode.NONE
                velocity?.recycle(); velocity = null
            }
        }
        return true
    }

    private fun clickAtCursor(c: RfbClient, button: Int) {
        val x = cursorX.toInt(); val y = cursorY.toInt()
        focusY = cursorY * fbSy - panY
        c.pointer(x, y, button)
        c.pointer(x, y, 0)
    }

    // ------------------------------------------------------------ real mouse

    private fun mouseEvent(e: MotionEvent): Boolean {
        val c = client ?: return true
        c.pointer(fbX(e.x), fbY(e.y), buttons(e.buttonState))
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        val c = client ?: return super.onGenericMotionEvent(e)
        if (!e.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return super.onGenericMotionEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE -> c.pointer(fbX(e.x), fbY(e.y), buttons(e.buttonState))
            MotionEvent.ACTION_SCROLL -> {
                val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
                val x = fbX(e.x); val y = fbY(e.y)
                if (v > 0) wheel(c, x, y, WHEEL_UP) else if (v < 0) wheel(c, x, y, WHEEL_DOWN)
                if (h > 0) wheel(c, x, y, WHEEL_RIGHT) else if (h < 0) wheel(c, x, y, WHEEL_LEFT)
            }
            else -> return super.onGenericMotionEvent(e)
        }
        return true
    }

    private fun buttons(state: Int): Int {
        var b = 0
        if (state and MotionEvent.BUTTON_PRIMARY != 0) b = b or LEFT
        if (state and MotionEvent.BUTTON_TERTIARY != 0) b = b or MIDDLE
        if (state and MotionEvent.BUTTON_SECONDARY != 0) b = b or RIGHT
        return b
    }

    // ------------------------------------------------------------ keyboard

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_NONE
        return KeyInput()
    }

    private fun send(keysym: Int) {
        keySink?.invoke(keysym) ?: client?.keyPress(keysym)
    }

    private fun sendText(text: CharSequence) {
        // Latin letters go as keys (so Ctrl/Alt from the key bar apply); other scripts
        // (Hindi, emoji, …) are typed by the client through the clipboard.
        val run = StringBuilder()
        fun flush() { if (run.isNotEmpty()) { client?.type(run.toString()); run.setLength(0) } }
        text.codePoints().forEach { cp ->
            if (cp < 0x100) { flush(); send(Keysyms.forChar(cp)) } else run.appendCodePoint(cp)
        }
        flush()
    }

    /** Turns what the on-screen keyboard does into key presses. */
    private inner class KeyInput : BaseInputConnection(this, false) {
        private var composing = ""

        private fun replace(old: String, new: String) {
            var p = 0
            while (p < old.length && p < new.length && old[p] == new[p]) p++
            repeat(old.length - p) { send(Keysyms.BACKSPACE) }
            sendText(new.substring(p))
        }

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            replace(composing, text.toString())
            composing = ""
            return true
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            replace(composing, text.toString())
            composing = text.toString()
            return true
        }

        override fun finishComposingText(): Boolean {
            composing = ""
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            repeat(beforeLength.coerceAtMost(64)) { send(Keysyms.BACKSPACE) }
            repeat(afterLength.coerceAtMost(64)) { send(Keysyms.DELETE) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val sym = Keysyms.forAndroidKey(event.keyCode)
                if (sym != 0) send(sym)
                else if (event.unicodeChar != 0) send(Keysyms.forChar(event.unicodeChar))
            }
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            send(Keysyms.RETURN)
            return true
        }

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""
    }

    companion object {
        const val LEFT = 1
        const val MIDDLE = 2
        const val RIGHT = 4
        const val WHEEL_UP = 8
        const val WHEEL_DOWN = 16
        const val WHEEL_LEFT = 32
        const val WHEEL_RIGHT = 64
        private const val DOUBLE_TAP_MS = 300L
    }
}
