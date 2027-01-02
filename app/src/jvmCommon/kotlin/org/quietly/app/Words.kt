package org.quietly.app

import kotlin.random.Random

/** Passphrases that are easy to write down: six of 7776 words are about 77 bits. Only computers have the lists. */
object Words {
    internal fun list(english: Boolean): List<String> =
        Words::class.java.getResourceAsStream("/words-${if (english) "en" else "uk"}.txt")!!.bufferedReader().use { it.readLines() }.filter { it.isNotEmpty() }

    fun passphrase(english: Boolean, random: Random): String = list(english).let { all -> List(6) { all[random.nextInt(all.size)] } }.joinToString(" ")
}
