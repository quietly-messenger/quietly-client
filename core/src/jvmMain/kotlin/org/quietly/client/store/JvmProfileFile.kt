package org.quietly.client.store

import java.io.IOException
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
 * same directory and then renamed over the old one, so a crash never leaves a
 * half-written profile, and symlinks are refused so another local user cannot
 * redirect the write.
 */
class JvmProfileFile(private val path: Path) : ProfileFile {
    private val posix = path.fileSystem.supportedFileAttributeViews().contains("posix")

    override fun exists() = Files.exists(path, LinkOption.NOFOLLOW_LINKS)

    override fun read(): ByteArray {
        if (Files.isSymbolicLink(path)) throw IOException("refusing to read a symlinked profile")
        val size = Files.size(path)
        if (size > MAX_SIZE) throw IOException("profile file is too large")
        return Files.readAllBytes(path)
    }

    override fun writeAtomically(bytes: ByteArray) {
        val dir = path.toAbsolutePath().parent
        if (!Files.exists(dir)) {
            if (posix) {
                Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
            } else {
                Files.createDirectories(dir)
            }
        }
        if (Files.isSymbolicLink(path)) throw IOException("refusing to overwrite a symlinked profile")
        val tmp = dir.resolve("${path.fileName}.tmp")
        Files.deleteIfExists(tmp)
        if (posix) {
            Files.createFile(tmp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else {
            Files.createFile(tmp)
        }
        Files.newOutputStream(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS).use {
            it.write(bytes)
            it.flush()
        }
        try {
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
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
