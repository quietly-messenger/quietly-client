package org.quietly.client.store

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * The encrypted profile on disk. The file and its directory are created owner-only
 * (0600/0700 on POSIX systems), the profile is written to a temporary file in the
 * same directory, flushed to disk and then renamed over the old one, so neither a
 * crash nor a power cut leaves a half-written profile, and symlinks are refused so
 * another local user cannot redirect the write. A `<name>.lock` file carries the
 * cross-process lock.
 */
class JvmProfileFile(private val path: Path) : ProfileFile {
    private val posix = path.fileSystem.supportedFileAttributeViews().contains("posix")
    private var lockChannel: FileChannel? = null
    private var lock: FileLock? = null

    private fun ensureDir(): Path {
        val dir = path.toAbsolutePath().parent
        if (!Files.exists(dir)) {
            if (posix) {
                Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
            } else {
                Files.createDirectories(dir)
            }
        }
        return dir
    }

    override fun acquireExclusive(): Boolean {
        if (lock != null) return true
        val lockPath = ensureDir().resolve("${path.fileName}.lock")
        if (Files.isSymbolicLink(lockPath)) throw IOException("refusing a symlinked lock file")
        val ch = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
        val l = try {
            ch.tryLock()
        } catch (e: OverlappingFileLockException) {
            null
        }
        if (l == null) {
            ch.close()
            return false
        }
        lockChannel = ch
        lock = l
        return true
    }

    override fun releaseExclusive() {
        try {
            lock?.release()
        } finally {
            lockChannel?.close()
            lock = null
            lockChannel = null
        }
    }

    override fun delete() {
        Files.deleteIfExists(path)
    }

    override fun exists() = Files.exists(path, LinkOption.NOFOLLOW_LINKS)

    override fun read(): ByteArray {
        if (Files.isSymbolicLink(path)) throw IOException("refusing to read a symlinked profile")
        val size = Files.size(path)
        if (size > MAX_SIZE) throw IOException("profile file is too large")
        return Files.readAllBytes(path)
    }

    override fun writeAtomically(bytes: ByteArray) {
        val dir = ensureDir()
        if (Files.isSymbolicLink(path)) throw IOException("refusing to overwrite a symlinked profile")
        val tmp = dir.resolve("${path.fileName}.${System.nanoTime()}.tmp")
        if (posix) {
            Files.createFile(tmp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else {
            Files.createFile(tmp)
        }
        try {
            FileChannel.open(tmp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { ch ->
                val buf = java.nio.ByteBuffer.wrap(bytes)
                while (buf.hasRemaining()) ch.write(buf)
                ch.force(true) // data on disk before the rename makes it visible
            }
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
        // Make the rename itself durable. Opening a directory for sync is not possible everywhere.
        try {
            FileChannel.open(dir, StandardOpenOption.READ).use { it.force(true) }
        } catch (e: IOException) {
        } catch (e: UnsupportedOperationException) {
        }
    }

    companion object {
        private const val MAX_SIZE = 256L * 1024 * 1024

        /** `$XDG_DATA_HOME/quietly` (or `~/.local/share/quietly`) on Linux, `~/.quietly` elsewhere. */
        fun defaultPath(profile: String = "default"): Path {
            require(Regex("^[a-z0-9_-]{1,32}$").matches(profile)) { "profile names use a-z, 0-9, _ and -" }
            val home = Path.of(System.getProperty("user.home"))
            val os = System.getProperty("os.name").lowercase()
            val base = when {
                os.contains("linux") -> System.getenv("XDG_DATA_HOME")?.takeIf { it.startsWith("/") }?.let { Path.of(it) }
                    ?: home.resolve(".local/share")
                else -> home
            }
            val dir = if (os.contains("linux")) base.resolve("quietly") else base.resolve(".quietly")
            return dir.resolve("$profile.qstate")
        }
    }
}
