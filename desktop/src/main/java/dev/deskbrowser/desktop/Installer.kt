package dev.deskbrowser.desktop

import android.content.Context
import android.os.StatFs
import dev.deskbrowser.desktop.core.TarExtractor
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Gets the browser's Linux system onto the phone once: downloads the package (resuming
 * if the connection drops) and unpacks it into the app's private storage.
 */
class Installer(private val context: Context) {

    fun interface Progress {
        /** [fraction] 0..1 of the whole job; [label] says what's happening. */
        fun update(fraction: Float, label: String)
    }

    val rootfs: File get() = File(context.filesDir, "rootfs")
    private val marker get() = File(rootfs, ".desk-version")

    fun isInstalled(): Boolean = marker.exists() && marker.readText().trim() == BuildConfig.ROOTFS_VERSION

    fun install(progress: Progress) {
        val archive = File(context.filesDir, "rootfs.tar.gz.part")
        val needed = 1_400L shl 20
        val free = StatFs(context.filesDir.path).availableBytes + (if (archive.exists()) archive.length() else 0)
        if (free < needed) {
            throw IOException(
                "Not enough free space. Free up %.1f GB and try again.".format((needed - free) / 1e9 + 0.1)
            )
        }
        download(archive, progress)
        extract(archive, progress)
        archive.delete()
    }

    private fun download(target: File, progress: Progress) {
        var attempt = 0
        while (true) {
            try {
                downloadOnce(target, progress)
                return
            } catch (e: IOException) {
                if (++attempt >= 5) throw IOException("Download failed. Check your internet and try again.", e)
                progress.update(0f, "Connection lost, retrying…")
                Thread.sleep(2000L * attempt)
            }
        }
    }

    private fun downloadOnce(target: File, progress: Progress) {
        var url = URL(BuildConfig.ROOTFS_URL)
        var conn: HttpURLConnection
        var redirects = 0
        val have = if (target.exists()) target.length() else 0L
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
            val code = conn.responseCode
            if (code in 300..399 && redirects++ < 8) {
                url = URL(url, conn.getHeaderField("Location"))
                conn.disconnect()
                continue
            }
            break
        }
        val code = conn.responseCode
        val append = code == 206
        if (code == 416) { // already complete
            conn.disconnect()
            return
        }
        if (code != 200 && code != 206) throw IOException("Server answered $code")
        val start = if (append) have else 0L
        val total = start + conn.contentLengthLong.coerceAtLeast(0)
        conn.inputStream.use { input ->
            java.io.FileOutputStream(target, append).use { out ->
                val buf = ByteArray(1 shl 16)
                var done = start
                var lastShown = 0L
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    done += r
                    if (done - lastShown > (512 shl 10)) {
                        lastShown = done
                        val f = if (total > 0) done.toFloat() / total else 0f
                        progress.update(
                            f * DOWNLOAD_SHARE,
                            "Downloading Chrome… %d of %d MB".format(done shr 20, total shr 20),
                        )
                    }
                }
                if (total > start && done < total) throw IOException("Download cut short")
            }
        }
    }

    private fun extract(archive: File, progress: Progress) {
        val temp = File(context.filesDir, "rootfs.new")
        temp.deleteRecursivelySafe()
        val size = archive.length().coerceAtLeast(1)
        val counting = CountingStream(archive.inputStream().buffered(1 shl 16))
        var last = 0L
        GZIPInputStream(counting, 1 shl 16).use { gz ->
            TarExtractor(temp).extract(gz) {
                if (counting.count - last > (1 shl 20)) {
                    last = counting.count
                    val f = counting.count.toFloat() / size
                    progress.update(DOWNLOAD_SHARE + f * (1 - DOWNLOAD_SHARE), "Setting up… ${(f * 100).toInt()}%")
                }
            }
        }
        rootfs.deleteRecursivelySafe()
        if (!temp.renameTo(rootfs)) throw IOException("Couldn't finish setting up")
        marker.writeText(BuildConfig.ROOTFS_VERSION)
        progress.update(1f, "Ready")
    }

    private class CountingStream(s: InputStream) : FilterInputStream(s) {
        var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count += it }
    }

    companion object {
        private const val DOWNLOAD_SHARE = 0.6f
    }
}

/** Deletes a tree without following symlinks out of it. */
fun File.deleteRecursivelySafe() {
    val p = toPath()
    if (!java.nio.file.Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    java.nio.file.Files.walkFileTree(p, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
        override fun preVisitDirectory(dir: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes) =
            java.nio.file.FileVisitResult.CONTINUE.also { dir.toFile().setWritable(true); dir.toFile().setExecutable(true) }
        override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes) =
            java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.deleteIfExists(file) }
        override fun visitFileFailed(file: java.nio.file.Path, exc: IOException) =
            java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.deleteIfExists(file) }
        override fun postVisitDirectory(dir: java.nio.file.Path, exc: IOException?) =
            java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.deleteIfExists(dir) }
    })
}
