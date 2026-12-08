package dev.deskbrowser.desktop.core

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A small VNC (RFB 3.8) client for a local display server. Plain Kotlin/JVM, no Android.
 *
 * The framebuffer is kept in [pixels] as RGBA bytes (Android's ARGB_8888 memory layout,
 * alpha always 0xFF), so it can be copied straight into a Bitmap. Read it holding [lock].
 * Supported: Raw and CopyRect updates, server-side resize (DesktopSize and
 * ExtendedDesktopSize, so the client can ask for a new size), pointer, keys, clipboard.
 */
class RfbClient(private val listener: Listener) {

    interface Listener {
        /** The framebuffer changed size (also called once after connecting). */
        fun onResize(width: Int, height: Int)

        /** A screen update finished; the dirty area is [x, y, w, h]. */
        fun onUpdate(x: Int, y: Int, w: Int, h: Int)

        fun onClipboard(text: String) {}

        fun onClosed(error: Throwable?) {}
    }

    val lock = Any()

    @Volatile var width = 0
        private set
    @Volatile var height = 0
        private set

    /** R,G,B,A bytes per pixel, row-major, [width] * [height] * 4. Guarded by [lock]. */
    var pixels = ByteArray(0)
        private set

    private var connection: Closeable? = null
    private lateinit var input: DataInputStream
    private lateinit var output: DataOutputStream
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "rfb-writer").apply { isDaemon = true } }
    private var reader: Thread? = null
    @Volatile private var closed = false
    private var screenId = 0L
    private var screenFlags = 0L
    private var extendedResize = false

    /** Connects over TCP and finishes the handshake (blocking), then reads updates on a thread. */
    fun connect(host: String, port: Int, timeoutMs: Int = 5000) {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), timeoutMs)
        open(s.getInputStream(), s.getOutputStream(), s)
    }

    /** Runs the protocol over any connected stream pair (e.g. a Unix socket). */
    fun open(inStream: InputStream, outStream: OutputStream, closeable: Closeable) {
        connection = closeable
        input = DataInputStream(BufferedInputStream(inStream, 1 shl 16))
        output = DataOutputStream(BufferedOutputStream(outStream, 1 shl 14))
        try {
            handshake()
        } catch (e: Exception) {
            close()
            throw e
        }
        reader = Thread({ readLoop() }, "rfb-reader").apply { isDaemon = true; start() }
    }

    private fun handshake() {
        val version = ByteArray(12)
        input.readFully(version)
        val v = String(version, Charsets.US_ASCII)
        if (!v.startsWith("RFB ")) throw IOException("Not a VNC server: $v")
        output.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
        output.flush()

        val count = input.readUnsignedByte()
        if (count == 0) throw IOException("Server refused: " + readString())
        val types = ByteArray(count).also { input.readFully(it) }
        if (types.none { it.toInt() == 1 }) throw IOException("Server needs a password")
        output.writeByte(1) // security type None
        output.flush()
        if (input.readInt() != 0) throw IOException("Security handshake failed: " + readString())

        output.writeByte(1) // shared session
        output.flush()

        val w = input.readUnsignedShort()
        val h = input.readUnsignedShort()
        input.skipBytes(16) // server pixel format; we set our own
        readString() // desktop name
        resize(w, h)

        // 32 bpp, depth 24, little endian, true colour, R<<0 G<<8 B<<16 → bytes R,G,B,pad.
        output.writeByte(0)
        output.write(ByteArray(3))
        output.writeByte(32); output.writeByte(24); output.writeByte(0); output.writeByte(1)
        output.writeShort(255); output.writeShort(255); output.writeShort(255)
        output.writeByte(0); output.writeByte(8); output.writeByte(16)
        output.write(ByteArray(3))

        val encodings = intArrayOf(
            ENC_COPYRECT, ENC_RAW, ENC_EXTENDED_DESKTOP_SIZE, ENC_DESKTOP_SIZE, ENC_LAST_RECT, ENC_EXTENDED_CLIPBOARD,
        )
        output.writeByte(2)
        output.writeByte(0)
        output.writeShort(encodings.size)
        for (e in encodings) output.writeInt(e)

        writeUpdateRequest(incremental = false)
        output.flush()
    }

    private fun readString(): String {
        val len = input.readInt()
        if (len < 0 || len > (1 shl 20)) throw IOException("Bad string length $len")
        val b = ByteArray(len)
        input.readFully(b)
        return String(b, Charsets.ISO_8859_1)
    }

    private fun resize(w: Int, h: Int) {
        synchronized(lock) {
            width = w
            height = h
            pixels = ByteArray(w * h * 4)
        }
        listener.onResize(w, h)
    }

    // ------------------------------------------------------------- reading

    private fun readLoop() {
        var error: Throwable? = null
        try {
            while (!closed) {
                when (val type = input.readUnsignedByte()) {
                    0 -> readFramebufferUpdate()
                    1 -> { // colour map: not used with true colour; skip it
                        input.readUnsignedByte(); input.readUnsignedShort()
                        val n = input.readUnsignedShort()
                        input.skipBytes(n * 6)
                    }
                    2 -> Unit // bell
                    3 -> {
                        input.skipBytes(3)
                        val len = input.readInt()
                        if (len < 0) {
                            val b = ByteArray(-len)
                            input.readFully(b)
                            readExtendedClipboard(b)
                        } else {
                            val b = ByteArray(len)
                            input.readFully(b)
                            listener.onClipboard(String(b, Charsets.ISO_8859_1))
                        }
                    }
                    else -> throw IOException("Unknown server message $type")
                }
            }
        } catch (e: EOFException) {
            if (!closed) error = e
        } catch (e: Throwable) {
            if (!closed) error = e
        } finally {
            close()
            listener.onClosed(error)
        }
    }

    private var rowBuf = ByteArray(0)

    private fun readFramebufferUpdate() {
        input.readUnsignedByte()
        val rects = input.readUnsignedShort()
        var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = 0; var y1 = 0
        var resized = false
        for (i in 0 until rects) {
            val x = input.readUnsignedShort()
            val y = input.readUnsignedShort()
            val w = input.readUnsignedShort()
            val h = input.readUnsignedShort()
            val enc = input.readInt()
            when (enc) {
                ENC_RAW -> readRaw(x, y, w, h)
                ENC_COPYRECT -> {
                    val sx = input.readUnsignedShort()
                    val sy = input.readUnsignedShort()
                    copyRect(sx, sy, x, y, w, h)
                }
                ENC_DESKTOP_SIZE -> { resize(w, h); resized = true; continue }
                ENC_EXTENDED_DESKTOP_SIZE -> {
                    val screens = input.readUnsignedByte()
                    input.skipBytes(3)
                    for (s in 0 until screens) {
                        val id = input.readInt().toLong() and 0xffffffffL
                        input.skipBytes(8)
                        val flags = input.readInt().toLong() and 0xffffffffL
                        if (s == 0) { screenId = id; screenFlags = flags }
                    }
                    extendedResize = true
                    // x = reason, y = status. Status 0 = the size applies.
                    if (y == 0 && (w != width || h != height)) { resize(w, h); resized = true }
                    continue
                }
                ENC_LAST_RECT -> break
                else -> throw IOException("Unsupported encoding $enc")
            }
            if (w > 0 && h > 0) {
                x0 = minOf(x0, x); y0 = minOf(y0, y); x1 = maxOf(x1, x + w); y1 = maxOf(y1, y + h)
            }
        }
        if (resized) {
            listener.onUpdate(0, 0, width, height)
            sendAsync { writeUpdateRequest(incremental = false) }
        } else {
            if (x1 > x0 && y1 > y0) listener.onUpdate(x0, y0, x1 - x0, y1 - y0)
            sendAsync { writeUpdateRequest(incremental = true) }
        }
    }

    private fun readRaw(x: Int, y: Int, w: Int, h: Int) {
        val rowBytes = w * 4
        if (rowBuf.size < rowBytes) rowBuf = ByteArray(rowBytes)
        val buf = rowBuf
        for (row in 0 until h) {
            input.readFully(buf, 0, rowBytes)
            var i = 3
            while (i < rowBytes) { buf[i] = -1; i += 4 } // opaque
            synchronized(lock) {
                val fbW = width
                val py = y + row
                if (py >= height || x >= fbW) return@synchronized
                val cols = minOf(w, fbW - x)
                System.arraycopy(buf, 0, pixels, (py * fbW + x) * 4, cols * 4)
            }
        }
    }

    private fun copyRect(sx: Int, sy: Int, dx: Int, dy: Int, w: Int, h: Int) = synchronized(lock) {
        val fbW = width
        if (sx + w > fbW || dx + w > fbW || sy + h > height || dy + h > height) return@synchronized
        val px = pixels
        val n = w * 4
        if (dy > sy) {
            for (row in h - 1 downTo 0) System.arraycopy(px, ((sy + row) * fbW + sx) * 4, px, ((dy + row) * fbW + dx) * 4, n)
        } else {
            for (row in 0 until h) System.arraycopy(px, ((sy + row) * fbW + sx) * 4, px, ((dy + row) * fbW + dx) * 4, n)
        }
    }

    // ------------------------------------------------------------- writing

    private fun writeUpdateRequest(incremental: Boolean) {
        output.writeByte(3)
        output.writeByte(if (incremental) 1 else 0)
        output.writeShort(0); output.writeShort(0)
        output.writeShort(width); output.writeShort(height)
        output.flush()
    }

    private val outLock = Any()

    private fun sendAsync(block: () -> Unit) {
        if (closed) return
        try {
            writer.execute {
                try { if (!closed) synchronized(outLock) { block() } } catch (e: IOException) { close() }
            }
        } catch (_: Exception) {
            // executor shut down
        }
    }

    /** [buttons]: bit 0 left, 1 middle, 2 right, 3/4 wheel up/down, 5/6 wheel left/right. */
    fun pointer(x: Int, y: Int, buttons: Int) = sendAsync {
        output.writeByte(5)
        output.writeByte(buttons)
        output.writeShort(x.coerceIn(0, maxOf(0, width - 1)))
        output.writeShort(y.coerceIn(0, maxOf(0, height - 1)))
        output.flush()
    }

    fun key(keysym: Int, down: Boolean) = sendAsync {
        output.writeByte(4)
        output.writeByte(if (down) 1 else 0)
        output.writeShort(0)
        output.writeInt(keysym)
        output.flush()
    }

    @Volatile private var provided: java.util.concurrent.CountDownLatch? = null

    /**
     * Types [text]. Latin-1 goes as key presses. Other scripts (Hindi, emoji, …) are
     * pasted through the clipboard, one piece at a time: typing them as keys makes the
     * server invent keys on the fly, which apps sometimes misread.
     */
    fun type(text: String) {
        val run = StringBuilder()
        fun flushRun() {
            if (run.isEmpty()) return
            val piece = run.toString()
            run.setLength(0)
            if (!extendedClipboard) {
                piece.codePoints().forEach { keyPress(0x01000000 or it) }
                return
            }
            sendAsync {
                val latch = java.util.concurrent.CountDownLatch(1)
                provided = latch
                outgoingClip = piece
                writeClipFlags(CLIP_NOTIFY or CLIP_TEXT)
                writeKey(0xffe3, true); writeKey('v'.code, true); writeKey('v'.code, false); writeKey(0xffe3, false)
            }
            // Wait (on the writer, so later keys stay in order) until the app has taken it.
            sendAsync0 {
                provided?.await(1500, TimeUnit.MILLISECONDS)
                Thread.sleep(15)
            }
        }
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == '\n'.code -> { flushRun(); keyPress(0xff0d) }
                cp == '\t'.code -> { flushRun(); keyPress(0xff09) }
                cp < 0x100 -> { flushRun(); keyPress(cp) }
                else -> run.appendCodePoint(cp)
            }
        }
        flushRun()
    }

    /** Runs on the writer thread without holding the output lock (for waiting). */
    private fun sendAsync0(block: () -> Unit) {
        if (closed) return
        try { writer.execute { try { if (!closed) block() } catch (_: Exception) {} } } catch (_: Exception) {}
    }

    private fun writeKey(keysym: Int, down: Boolean) {
        output.writeByte(4)
        output.writeByte(if (down) 1 else 0)
        output.writeShort(0)
        output.writeInt(keysym)
        output.flush()
    }

    fun keyPress(keysym: Int) {
        key(keysym, true)
        key(keysym, false)
    }

    /**
     * Offers [text] as the desktop's clipboard. With extended clipboard support (UTF-8)
     * the server fetches it when an app pastes; otherwise it's sent as Latin-1.
     */
    fun clipboard(text: String) = sendAsync {
        if (extendedClipboard) {
            outgoingClip = text
            writeClipFlags(CLIP_NOTIFY or CLIP_TEXT)
        } else {
            val b = text.toByteArray(Charsets.ISO_8859_1)
            output.writeByte(6)
            output.write(ByteArray(3))
            output.writeInt(b.size)
            output.write(b)
            output.flush()
        }
    }

    // ------------------------------------------------- extended clipboard (UTF-8)

    @Volatile private var extendedClipboard = false
    @Volatile private var outgoingClip: String? = null

    private fun readExtendedClipboard(b: ByteArray) {
        if (b.size < 4) return
        val flags = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        when {
            flags and CLIP_CAPS != 0 -> {
                extendedClipboard = true
                sendAsync {
                    // Our caps: text only, up to 8 MB, and every action.
                    output.writeByte(6)
                    output.write(ByteArray(3))
                    output.writeInt(-8)
                    output.writeInt(CLIP_CAPS or CLIP_TEXT or CLIP_REQUEST or CLIP_PEEK or CLIP_NOTIFY or CLIP_PROVIDE)
                    output.writeInt(8 shl 20)
                    output.flush()
                }
            }
            flags and CLIP_NOTIFY != 0 -> if (flags and CLIP_TEXT != 0) sendAsync { writeClipFlags(CLIP_REQUEST or CLIP_TEXT) }
            flags and CLIP_REQUEST != 0 -> {
                // Answered right here (not queued): a paste may be waiting for it.
                val text = outgoingClip
                if (text != null && flags and CLIP_TEXT != 0) {
                    val data = text.replace("\r\n", "\n").replace("\n", "\r\n").toByteArray(Charsets.UTF_8) + 0.toByte()
                    val raw = java.io.ByteArrayOutputStream()
                    java.io.DataOutputStream(raw).apply { writeInt(data.size); write(data) }
                    val deflater = java.util.zip.Deflater()
                    val zipped = java.io.ByteArrayOutputStream()
                    java.util.zip.DeflaterOutputStream(zipped, deflater).use { it.write(raw.toByteArray()) }
                    deflater.end()
                    val z = zipped.toByteArray()
                    synchronized(outLock) {
                        output.writeByte(6)
                        output.write(ByteArray(3))
                        output.writeInt(-(4 + z.size))
                        output.writeInt(CLIP_PROVIDE or CLIP_TEXT)
                        output.write(z)
                        output.flush()
                    }
                }
                provided?.countDown()
            }
            flags and CLIP_PEEK != 0 -> sendAsync {
                writeClipFlags(CLIP_NOTIFY or (if (outgoingClip != null) CLIP_TEXT else 0))
            }
            flags and CLIP_PROVIDE != 0 -> if (flags and CLIP_TEXT != 0) {
                val inflater = java.util.zip.Inflater()
                try {
                    val d = java.io.DataInputStream(
                        java.util.zip.InflaterInputStream(java.io.ByteArrayInputStream(b, 4, b.size - 4), inflater)
                    )
                    val len = d.readInt()
                    if (len in 0..(16 shl 20)) {
                        val t = ByteArray(len)
                        d.readFully(t)
                        var end = t.size
                        while (end > 0 && t[end - 1].toInt() == 0) end--
                        listener.onClipboard(String(t, 0, end, Charsets.UTF_8).replace("\r\n", "\n"))
                    }
                } catch (_: IOException) {
                } finally {
                    inflater.end()
                }
            }
        }
    }

    private fun writeClipFlags(flags: Int) {
        output.writeByte(6)
        output.write(ByteArray(3))
        output.writeInt(-4)
        output.writeInt(flags)
        output.flush()
    }

    /** Asks the server for a new screen size (needs ExtendedDesktopSize support). */
    fun requestSize(w: Int, h: Int) = sendAsync {
        if (!extendedResize || (w == width && h == height)) return@sendAsync
        output.writeByte(251)
        output.writeByte(0)
        output.writeShort(w); output.writeShort(h)
        output.writeByte(1); output.writeByte(0)
        output.writeInt(screenId.toInt())
        output.writeShort(0); output.writeShort(0)
        output.writeShort(w); output.writeShort(h)
        output.writeInt(screenFlags.toInt())
        output.flush()
    }

    val supportsResize: Boolean get() = extendedResize

    fun close() {
        if (closed) return
        closed = true
        try { connection?.close() } catch (_: IOException) {}
        writer.shutdown()
        writer.awaitTermination(100, TimeUnit.MILLISECONDS)
    }

    companion object {
        const val ENC_RAW = 0
        const val ENC_COPYRECT = 1
        const val ENC_DESKTOP_SIZE = -223
        const val ENC_LAST_RECT = -224
        const val ENC_EXTENDED_DESKTOP_SIZE = -308
        const val ENC_EXTENDED_CLIPBOARD = 0xC0A1E5CE.toInt()

        private const val CLIP_TEXT = 1
        private const val CLIP_CAPS = 1 shl 24
        private const val CLIP_REQUEST = 1 shl 25
        private const val CLIP_PEEK = 1 shl 26
        private const val CLIP_NOTIFY = 1 shl 27
        private const val CLIP_PROVIDE = 1 shl 28
    }
}
