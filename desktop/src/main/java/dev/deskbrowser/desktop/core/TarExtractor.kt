package dev.deskbrowser.desktop.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/**
 * Unpacks a tar stream (ustar, GNU long names, pax) into a directory: files with their
 * permission bits, directories, symlinks, and hard links (copied, since Android doesn't
 * allow hard links in app storage). Entries can't escape the target directory.
 */
class TarExtractor(private val root: File) {

    private val rootPath = root.canonicalFile.toPath()
    private val pendingDirModes = mutableListOf<Pair<File, Int>>()

    fun extract(stream: InputStream, onEntry: (String) -> Unit = {}) {
        root.mkdirs()
        val header = ByteArray(512)
        var longName: String? = null
        var longLink: String? = null
        var paxPath: String? = null
        var paxLink: String? = null
        while (true) {
            if (!readBlock(stream, header)) break
            if (header.all { it.toInt() == 0 }) break // end of archive
            val size = parseOctal(header, 124, 12)
            val type = header[156].toInt().toChar()
            when (type) {
                'L' -> { longName = readText(stream, size); continue }
                'K' -> { longLink = readText(stream, size); continue }
                'x' -> {
                    val pax = parsePax(readText(stream, size))
                    paxPath = pax["path"]; paxLink = pax["linkpath"]
                    continue
                }
                'g' -> { skip(stream, padded(size)); continue }
            }
            val name = paxPath ?: longName ?: headerName(header)
            val link = paxLink ?: longLink ?: cString(header, 157, 100)
            longName = null; longLink = null; paxPath = null; paxLink = null
            val mode = parseOctal(header, 100, 8).toInt()

            val target = resolve(name)
            if (target == null) { skip(stream, padded(size)); continue }
            onEntry(name)
            when (type) {
                '5' -> {
                    target.mkdirs()
                    pendingDirModes += target to mode
                }
                '2' -> {
                    target.parentFile?.mkdirs()
                    deleteIfExists(target)
                    Files.createSymbolicLink(target.toPath(), Paths.get(link))
                }
                '1' -> {
                    val source = resolve(link)
                    target.parentFile?.mkdirs()
                    deleteIfExists(target)
                    if (source != null && source.exists()) {
                        Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS)
                        setMode(target, mode)
                    }
                }
                '0', '\u0000', '7' -> {
                    target.parentFile?.mkdirs()
                    deleteIfExists(target)
                    target.outputStream().buffered(1 shl 16).use { out -> copy(stream, out, size) }
                    skip(stream, padded(size) - size)
                    setMode(target, mode)
                }
                else -> skip(stream, padded(size)) // devices, fifos: not needed
            }
        }
        // Directory modes last, so read-only directories don't block their own contents.
        for ((dir, mode) in pendingDirModes.asReversed()) setMode(dir, mode or 0b111_000_000)
    }

    private fun resolve(name: String): File? {
        val clean = name.removePrefix("./").trimStart('/')
        if (clean.isEmpty() || clean == ".") return null
        val p = rootPath.resolve(clean).normalize()
        if (!p.startsWith(rootPath)) return null
        return p.toFile()
    }

    private fun deleteIfExists(f: File) {
        val p = f.toPath()
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) return
        Files.deleteIfExists(p)
    }

    private fun setMode(f: File, mode: Int) {
        val perms = mutableSetOf<PosixFilePermission>()
        val all = PosixFilePermission.values() // OWNER_READ … OTHERS_EXECUTE, in bit order
        for (i in 0 until 9) if (mode and (1 shl (8 - i)) != 0) perms += all[i]
        perms += PosixFilePermission.OWNER_READ
        perms += PosixFilePermission.OWNER_WRITE
        try {
            Files.setPosixFilePermissions(f.toPath(), perms)
        } catch (_: Exception) {
            f.setReadable(true, false)
            if (mode and 0b001_001_001 != 0) f.setExecutable(true, false)
        }
    }

    private fun headerName(h: ByteArray): String {
        val name = cString(h, 0, 100)
        val magic = cString(h, 257, 6)
        val prefix = if (magic.startsWith("ustar")) cString(h, 345, 155) else ""
        return if (prefix.isNotEmpty()) "$prefix/$name" else name
    }

    private fun cString(b: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && b[end].toInt() != 0) end++
        return String(b, off, end - off, Charsets.UTF_8)
    }

    private fun parseOctal(b: ByteArray, off: Int, len: Int): Long {
        if (b[off].toInt() and 0x80 != 0) { // GNU base-256 for big sizes
            var v = 0L
            for (i in off + 1 until off + len) v = (v shl 8) or (b[i].toLong() and 0xFF)
            return v
        }
        val s = cString(b, off, len).trim()
        return if (s.isEmpty()) 0 else s.toLong(8)
    }

    private fun parsePax(text: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        var i = 0
        val bytes = text.toByteArray(Charsets.UTF_8)
        while (i < bytes.size) {
            var sp = i
            while (sp < bytes.size && bytes[sp] != ' '.code.toByte()) sp++
            val len = String(bytes, i, sp - i, Charsets.US_ASCII).toIntOrNull() ?: break
            val record = String(bytes, sp + 1, len - (sp - i) - 2, Charsets.UTF_8)
            val eq = record.indexOf('=')
            if (eq > 0) out[record.substring(0, eq)] = record.substring(eq + 1)
            i += len
        }
        return out
    }

    private fun padded(size: Long) = (size + 511) / 512 * 512

    private fun readText(s: InputStream, size: Long): String {
        if (size > (1 shl 20)) throw IOException("Header too large")
        val b = ByteArray(size.toInt())
        readFully(s, b, b.size)
        skip(s, padded(size) - size)
        return String(b, Charsets.UTF_8).trimEnd('\u0000')
    }

    private fun readBlock(s: InputStream, b: ByteArray): Boolean {
        var n = 0
        while (n < b.size) {
            val r = s.read(b, n, b.size - n)
            if (r < 0) return n != 0 && throw IOException("Truncated archive")
            n += r
        }
        return true
    }

    private fun readFully(s: InputStream, b: ByteArray, len: Int) {
        var n = 0
        while (n < len) {
            val r = s.read(b, n, len - n)
            if (r < 0) throw IOException("Truncated archive")
            n += r
        }
    }

    private val buf = ByteArray(1 shl 16)

    private fun copy(s: InputStream, out: java.io.OutputStream, size: Long) {
        var left = size
        while (left > 0) {
            val r = s.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) throw IOException("Truncated archive")
            out.write(buf, 0, r)
            left -= r
        }
    }

    private fun skip(s: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val r = s.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) throw IOException("Truncated archive")
            left -= r
        }
    }
}
