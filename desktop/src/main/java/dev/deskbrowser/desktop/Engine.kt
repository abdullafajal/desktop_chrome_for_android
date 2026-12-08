package dev.deskbrowser.desktop

import android.content.Context
import android.net.ConnectivityManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Environment
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.TimeZone

/**
 * Starts and stops the Linux side (display server + Chromium) under proot, and opens the
 * private socket the screen is read from. One per app process.
 */
object Engine {
    private const val TAG = "DeskEngine"

    @Volatile private var process: Process? = null

    val isRunning: Boolean get() = process?.isAlive == true

    private fun rootfs(ctx: Context) = File(ctx.filesDir, "rootfs")

    fun socketFile(ctx: Context) = File(rootfs(ctx), "tmp/.desk/vnc.sock")

    @Synchronized
    fun start(ctx: Context, width: Int, height: Int, scale: Float, openUrl: String? = null) {
        if (isRunning) {
            if (openUrl != null) openUrl(ctx, openUrl)
            return
        }
        val root = rootfs(ctx)
        prepare(ctx, root)
        File(root, "tmp/.desk").mkdirs()
        val urlFile = File(root, "tmp/.desk/open-url")
        if (openUrl != null) urlFile.writeText(openUrl) else urlFile.delete()
        socketFile(ctx).delete()

        val cmd = proot(ctx, root) + listOf(
            "/bin/sh", "/opt/desk/start.sh", width.toString(), height.toString(), "%.3f".format(java.util.Locale.US, scale),
        )
        val log = File(ctx.filesDir, "desk.log")
        val pb = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .redirectOutput(log)
        environment(ctx, pb.environment())
        process = pb.start()
        Log.i(TAG, "started ${width}x$height @ $scale")
    }

    @Synchronized
    fun stop() {
        process?.let {
            it.destroy()
            try { it.waitFor() } catch (_: InterruptedException) {}
        }
        process = null
    }

    /** Opens [url] as a new tab in the running browser. */
    fun openUrl(ctx: Context, url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        val root = rootfs(ctx)
        val cmd = proot(ctx, root) + listOf(
            "/usr/bin/env", "DISPLAY=:1", "HOME=/root", "GOOGLE_API_KEY=no",
            "/usr/bin/chromium", "--no-sandbox", "--test-type", "--enable-remote-extensions", url,
        )
        val pb = ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(File(ctx.filesDir, "open.log"))
        environment(ctx, pb.environment())
        Thread { try { pb.start().waitFor() } catch (e: Exception) { Log.w(TAG, "open failed", e) } }.start()
    }

    /** Connects to the screen; waits for the server to come up. */
    fun connect(ctx: Context, timeoutMs: Long): LocalSocket {
        val sock = socketFile(ctx)
        val until = System.currentTimeMillis() + timeoutMs
        var last: Exception? = null
        while (System.currentTimeMillis() < until) {
            if (!isRunning) throw IOException("The browser stopped")
            if (sock.exists()) {
                val s = LocalSocket()
                try {
                    s.connect(LocalSocketAddress(sock.path, LocalSocketAddress.Namespace.FILESYSTEM))
                    return s
                } catch (e: IOException) {
                    last = e
                    try { s.close() } catch (_: IOException) {}
                }
            }
            Thread.sleep(150)
        }
        throw IOException("The browser didn't start", last)
    }

    fun logTail(ctx: Context, lines: Int = 30): String = try {
        File(ctx.filesDir, "desk.log").readLines().takeLast(lines).joinToString("\n")
    } catch (_: IOException) { "" }

    // ------------------------------------------------------------------ setup

    private fun prepare(ctx: Context, root: File) {
        File(root, "root/Downloads").mkdirs()
        File(root, "root/Phone").mkdirs()

        // Start script (from the APK, so app updates can change it).
        val script = File(root, "opt/desk/start.sh")
        script.parentFile?.mkdirs()
        ctx.assets.open("desk/start.sh").use { inp -> script.outputStream().use { inp.copyTo(it) } }
        script.setExecutable(true, false)

        // DNS: Android has no resolv.conf; use the phone's current DNS servers.
        val resolv = File(root, "etc/resolv.conf")
        java.nio.file.Files.deleteIfExists(resolv.toPath())
        resolv.writeText(dnsServers(ctx).joinToString("") { "nameserver $it\n" })
        val hosts = File(root, "etc/hosts")
        java.nio.file.Files.deleteIfExists(hosts.toPath())
        hosts.writeText("127.0.0.1 localhost\n::1 localhost ip6-localhost\n")

        // Android hides some /proc files from apps; give programs harmless stand-ins.
        val fake = File(ctx.filesDir, "fakeproc").apply { mkdirs() }
        FAKE_PROC.forEach { (name, text) -> File(fake, name).writeText(text) }
    }

    private fun dnsServers(ctx: Context): List<String> {
        val out = mutableListOf<String>()
        try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            cm.getLinkProperties(cm.activeNetwork)?.dnsServers?.forEach { a ->
                a.hostAddress?.substringBefore('%')?.let { out += it }
            }
        } catch (_: Exception) {}
        // Fallbacks; also used when the phone's DNS is a private address Linux can't reach.
        out += "8.8.8.8"
        out += "1.1.1.1"
        return out.distinct().take(3)
    }

    private fun proot(ctx: Context, root: File): List<String> {
        val lib = ctx.applicationInfo.nativeLibraryDir
        val args = mutableListOf(
            "$lib/libproot.so",
            "--kill-on-exit", "--link2symlink", "--sysvipc", "-L", "-0",
            "-r", root.path,
            "-b", "/dev", "-b", "/proc", "-b", "/sys",
            "-b", "${File(root, "tmp").path}:/dev/shm",
            "-b", "/proc/self/fd:/dev/fd",
            "-w", "/root",
        )
        val fake = File(ctx.filesDir, "fakeproc")
        for ((name, _) in FAKE_PROC) {
            if (!File("/proc/$name").canRead()) args += listOf("-b", "${File(fake, name).path}:/proc/$name")
        }
        // Downloads go to the phone's Download folder, and uploads can pick any file on the
        // phone (shown as "Phone"), when the app has storage permission.
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (downloads.canWrite()) args += listOf("-b", "${downloads.path}:/root/Downloads")
        val phone = Environment.getExternalStorageDirectory()
        if (phone.canRead()) args += listOf("-b", "${phone.path}:/root/Phone")
        return args
    }

    private fun environment(ctx: Context, env: MutableMap<String, String>) {
        val lib = ctx.applicationInfo.nativeLibraryDir
        val tmp = File(ctx.cacheDir, "proot").apply { mkdirs() }
        env.clear()
        env["PROOT_LOADER"] = "$lib/libproot-loader.so"
        if (File("$lib/libproot-loader32.so").exists()) env["PROOT_LOADER_32"] = "$lib/libproot-loader32.so"
        env["PROOT_TMP_DIR"] = tmp.path
        env["LD_LIBRARY_PATH"] = lib
        env["HOME"] = "/root"
        env["USER"] = "root"
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["LANG"] = "C.UTF-8"
        env["TERM"] = "xterm-256color"
        env["TMPDIR"] = "/tmp"
        env["TZ"] = TimeZone.getDefault().id
    }

    private val FAKE_PROC = listOf(
        "loadavg" to "0.12 0.07 0.02 2/165 765\n",
        "uptime" to "7713.15 28745.67\n",
        "version" to "Linux version 6.1.0 (desk@android) (gcc) #1 SMP PREEMPT\n",
        "stat" to """
            cpu  1957 0 2877 93280 262 342 254 87 0 0
            cpu0 31 0 226 12027 82 10 4 9 0 0
            intr 63361 0 0 0 0 0 0 0 0 0
            ctxt 38014093
            btime 1700000000
            processes 26442
            procs_running 1
            procs_blocked 0
            softirq 75663 0 5903 6 25375 10774 0 243 11685 0 21677
        """.trimIndent() + "\n",
        "vmstat" to "nr_free_pages 146031\nnr_inactive_anon 196744\nnr_active_anon 33\npgpgin 0\npgpgout 0\n",
    )
}
