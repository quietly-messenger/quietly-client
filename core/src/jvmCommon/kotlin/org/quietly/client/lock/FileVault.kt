package org.quietly.client.lock

import org.quietly.client.engine.Vault
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** One folder with files that are encrypted already. */
class FileVault(private val folder: Path) : Vault {
    private fun path(name: String): Path {
        require(NAME.matches(name)) { "not a name of ours" }
        return folder.resolve(name)
    }

    override fun size(name: String): Long = path(name).let { if (it.isRegularFile(LinkOption.NOFOLLOW_LINKS)) it.fileSize() else 0 }

    override fun append(name: String): Vault.Out {
        val file = path(name)
        DurableFiles.createFolder(folder)
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) DurableFiles.create(file)
        val channel = FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS)
        return object : Vault.Out {
            override fun write(piece: ByteArray) {
                val b = ByteBuffer.wrap(piece)
                while (b.hasRemaining()) channel.write(b)
            }

            override fun finish() = channel.force(true)
            override fun close() = channel.close()
        }
    }

    override fun read(name: String, from: Long, size: Int): ByteArray {
        val b = ByteBuffer.allocate(size)
        FileChannel.open(path(name), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { c ->
            c.position(from)
            while (b.hasRemaining()) if (c.read(b) < 0) throw java.io.EOFException("the file is shorter than it was")
        }
        return b.array()
    }

    override fun delete(name: String) {
        Files.deleteIfExists(path(name))
    }

    override fun names(): List<String> = try {
        folder.listDirectoryEntries().map { it.name }.filter(NAME::matches)
    } catch (e: NoSuchFileException) {
        emptyList()
    }

    private companion object {
        val NAME = Regex("^[A-Za-z0-9_-]{22}$")
    }
}
