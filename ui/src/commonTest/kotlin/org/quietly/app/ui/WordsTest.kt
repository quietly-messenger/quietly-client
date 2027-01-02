package org.quietly.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WordsTest {
    private val uk = Strings(english = false)
    private val en = Strings(english = true)
    private val saturday = Moment(2027, 1, 2, 9, 5, 6, 20820)
    private fun ago(days: Int, year: Int = 2027, month: Int = 1, day: Int = 1) =
        Moment(year, month, day, 18, 7, (6 - 1 - days).mod(7) + 1, 20820L - days)

    @Test
    fun countsAgreeWithTheirNouns() {
        assertEquals(listOf("1 файл", "2 файли", "5 файлів", "11 файлів", "12 файлів", "21 файл", "22 файли", "112 файлів"), listOf(1, 2, 5, 11, 12, 21, 22, 112).map(uk::fileCount))
        assertEquals(listOf("0 files", "1 file", "2 files"), listOf(0, 1, 2).map(en::fileCount))
    }

    @Test
    fun sizes() {
        assertEquals("1 КБ", uk.size(3))
        assertEquals("99 КБ", uk.size(99_999))
        assertEquals("0,1 МБ", uk.size(100_000))
        assertEquals("3,1 МБ", uk.size(3_060_000))
        assertEquals("10.0 MB", en.size(9_990_000))
    }

    @Test
    fun datesGetShorterTheNearerTheyAre() {
        assertEquals("09:05", uk.short(saturday, saturday))
        assertEquals("пт", uk.short(ago(1), saturday))
        assertEquals("Вчора", uk.day(ago(1), saturday))
        assertEquals("Понеділок", uk.day(ago(5), saturday))
        assertEquals("26.12.2026", uk.short(ago(7, 2026, 12, 26), saturday))
        assertEquals("26 грудня 2026", uk.day(ago(7, 2026, 12, 26), saturday))
        // A clock that runs ahead must not turn into a weekday.
        assertEquals("3 січня", uk.day(Moment(2027, 1, 3, 0, 0, 7, 20821), saturday))
    }

    @Test
    fun countsEmojiAndNothingElse() {
        assertEquals(1, Emoji.count("❤️"))
        assertEquals(1, Emoji.count("👩‍💻"))
        assertEquals(1, Emoji.count("👍🏽"))
        assertEquals(2, Emoji.count("🇺🇦🇪🇺"))
        assertEquals(3, Emoji.count("😍😍😍"))
        for (text in listOf("", "a", "😍!", "😍 😍", "1", "\uD83D")) assertEquals(0, Emoji.count(text), text)
        for (one in Emoji.all) assertEquals(1, Emoji.count(one), one)
    }

    @Test
    fun refusesGuessablePins() {
        for (pin in listOf("000000", "121212", "123123", "123456", "987654", "890123")) assertTrue(PinRules.weak(pin), pin)
        for (pin in listOf("274913", "112233", "correct horse")) assertFalse(PinRules.weak(pin), pin)
    }

    @Test
    fun theErasingPinIsFarFromTheUsualOne() {
        assertTrue(PinRules.tooClose("274913", "274913"))
        assertTrue(PinRules.tooClose("274915", "274913"))
        assertTrue(PinRules.tooClose("2749135", "274913"))
        assertFalse(PinRules.tooClose("381913", "274913"))
    }
}
