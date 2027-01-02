package org.quietly.client.lock

import java.nio.ByteBuffer
import java.nio.file.Path

/** Wrong tries and the waits between them. On disk before a try is answered, so that stopping the app gains nothing. */
internal class Tries(private val file: Path, private val clock: LockClock) {
    var wrong = 0
        private set

    /** The next pair of the lock file that may still have its key. */
    var nextPair = 0
        private set
    private var boot = 0
    private var at = 0L

    init {
        val b = DurableFiles.read(file)
        if (b != null && b.size == SIZE) {
            val r = ByteBuffer.wrap(b)
            wrong = r.getInt().coerceIn(0, 1000)
            nextPair = r.getInt().coerceIn(0, 1000)
            boot = r.getInt()
            at = r.getLong()
        }
        // A restart begins the current wait again: the old clock says nothing about the time since.
        if (wrong > 0 && boot != clock.boot()) restartWait()
    }

    /** The value of [LockClock.elapsed] from which the next try is allowed. */
    fun waitUntil(): Long {
        val wait = WAITS[minOf(wrong, WAITS.size - 1)] * 1000L
        return if (wait == 0L) 0 else at + wait
    }

    fun mayTry() = clock.elapsed() >= waitUntil()

    /** Counts a try as wrong until [forget] says otherwise. */
    fun count() {
        wrong++
        restartWait()
    }

    fun usedPair(index: Int) {
        nextPair = index + 1
        save()
    }

    fun forget(pairs: Boolean) {
        if (wrong == 0 && (!pairs || nextPair == 0)) return
        wrong = 0
        if (pairs) nextPair = 0
        save()
    }

    private fun restartWait() {
        boot = clock.boot()
        at = clock.elapsed()
        save()
    }

    private fun save() = DurableFiles.write(file, ByteBuffer.allocate(SIZE).putInt(wrong).putInt(nextPair).putInt(boot).putLong(at).array())

    companion object {
        private const val SIZE = 20
        const val LIMIT = 10

        /** Seconds to wait after that many wrong tries (CLIENT_SECURITY.md §3.2). */
        private val WAITS = intArrayOf(0, 0, 0, 0, 30, 60, 300, 900, 3600, 10800)
    }
}
