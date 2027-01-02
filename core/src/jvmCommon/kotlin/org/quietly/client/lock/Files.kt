package org.quietly.client.lock

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries

/** Small files that must be there completely or not at all, also after a power cut. */
object DurableFiles {
    fun createFolder(folder: Path) {
        if (folder.exists()) return
        if (posix(folder)) {
            Files.createDirectories(folder, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        } else {
            Files.createDirectories(folder)
        }
    }

    fun write(file: Path, bytes: ByteArray) {
        val tmp = file.resolveSibling("${file.fileName}.new")
        Files.deleteIfExists(tmp)
        create(tmp)
        FileChannel.open(tmp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { c ->
            val b = ByteBuffer.wrap(bytes)
            while (b.hasRemaining()) c.write(b)
            c.force(true)
        }
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
        }
        syncFolder(file.parent)
    }

    fun read(file: Path): ByteArray? = if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.readAllBytes(file) else null

    fun delete(file: Path) {
        Files.deleteIfExists(file)
    }

    /** Writes noise over the old content first. On an SSD the old blocks may still survive. */
    fun overwrite(file: Path) {
        try {
            val size = Files.size(file)
            FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { c ->
                val b = ByteBuffer.wrap(Sealing.bytes(size.toInt()))
                while (b.hasRemaining()) c.write(b)
                c.force(true)
            }
        } catch (e: IOException) {
            // Deleting it still has to be tried.
        }
        Files.deleteIfExists(file)
    }

    /** Deletes everything in a folder and the folder. Goes on after an error and says whether all of it is gone. */
    fun deleteTree(path: Path): Boolean {
        var done = true
        if (path.isDirectory(LinkOption.NOFOLLOW_LINKS)) {
            val inside = try {
                path.listDirectoryEntries()
            } catch (e: IOException) {
                return false
            }
            for (p in inside) done = deleteTree(p) && done
        }
        return try {
            Files.deleteIfExists(path)
            done
        } catch (e: IOException) {
            false
        }
    }

    internal fun create(file: Path) {
        if (posix(file)) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else {
            Files.createFile(file)
        }
    }

    private fun posix(path: Path) = "posix" in path.fileSystem.supportedFileAttributeViews()

    /** Makes the new name durable. Not every system can do that for a folder. */
    private fun syncFolder(folder: Path) {
        try {
            FileChannel.open(folder, StandardOpenOption.READ).use { it.force(true) }
        } catch (e: IOException) {
            return
        }
    }
}
