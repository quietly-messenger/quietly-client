package org.quietly.demo

import org.quietly.app.core.MessageStatus
import org.quietly.app.core.Note

/** Ukrainian and English. */
typealias T = Pair<String, String>

const val DAY = 24 * 3_600_000L

/** Friday 15 January 2027, 19:24 on this device's clock. */
val DEMO_NOW: Long = demoMs(19, 24)

/** People, messages and servers are invented. */
class Msg(
    val id: String,
    var at: Long,
    val mine: Boolean,
    var text: T? = null,
    var photos: List<String> = emptyList(),
    var file: T? = null,
    val size: Long = 0,
    var status: MessageStatus = if (mine) MessageStatus.DELIVERED else MessageStatus.NONE,
    var progress: Int = 0,
    val quote: String? = null,
    val reactions: LinkedHashMap<String, MutableSet<String>> = LinkedHashMap(),
    var edited: Long? = null,
    var old: T? = null,
    var deleted: Boolean = false,
    val unreadable: Boolean = false,
    val note: Note? = null,
    /** Size of a photo that has not been downloaded. */
    var onServer: Long? = null,
)

class Chat(
    val id: String,
    var name: T,
    val user: String,
    val colour: Int,
    val messages: MutableList<Msg>,
    var verified: Boolean = false,
    var stopped: Boolean = false,
    var muted: Boolean = false,
    var unread: Int = 0,
    var draft: T? = null,
    var request: Boolean = false,
    var waiting: Boolean = false,
    var blocked: Boolean = false,
)

private var count = 0
private fun at(daysAgo: Int, h: Int, m: Int) = DEMO_NOW - daysAgo * DAY + ((h - 19) * 60 + (m - 24)) * 60_000L

private fun them(d: Int, h: Int, m: Int, uk: String, en: String, id: String? = null, photos: List<String> = emptyList()) =
    Msg(id ?: "m${++count}", at(d, h, m), false, uk to en, photos)

private fun me(d: Int, h: Int, m: Int, uk: String, en: String, photos: List<String> = emptyList(), quote: String? = null, reactions: List<Pair<String, String>> = emptyList()) =
    Msg("m${++count}", at(d, h, m), true, uk to en, photos, quote = quote, reactions = reactions.associateTo(LinkedHashMap()) { it.first to mutableSetOf(it.second) })

private fun photos(d: Int, h: Int, m: Int, mine: Boolean, list: List<String>, reactions: List<Pair<String, String>> = emptyList(), uk: String? = null, en: String = "", onServer: Long? = null) =
    Msg("m${++count}", at(d, h, m), mine, uk?.let { it to en }, list, reactions = reactions.associateTo(LinkedHashMap()) { it.first to mutableSetOf(it.second) }, onServer = onServer)

private fun note(d: Int, h: Int, m: Int, n: Note) = Msg("n${++count}", at(d, h, m), false, note = n)

fun demoChats(): MutableList<Chat> {
    count = 0
    return mutableListOf(olena(), taras(), marko(), maksym(), sofia(), nazar(), iryna(), yulia(), andrii())
}

private fun olena(): Chat {
    val list = mutableListOf(
        them(2, 20, 11, "Дивись, що знайшла на вихідні", "Look what I found for the weekend"),
        photos(2, 20, 12, false, listOf("house", "stream", "lake"), uk = "Хатинка біля річки, 40 хвилин від Яремче", en = "A cabin by the river, 40 minutes from Yaremche"),
        me(2, 20, 15, "Вау. Скільки за ніч?", "Wow. How much a night?"),
        them(2, 20, 15, "2400 за двох, сніданок входить", "2400 for two, breakfast included"),
        them(2, 20, 16, "Одна умова: заїзд до 18:00", "One condition: check in before 18:00", id = "cond"),
        me(2, 20, 19, "Встигнемо, якщо виїдемо о 12", "We can make it if we leave at 12", quote = "cond", reactions = listOf("👍" to "them")),
        them(1, 9, 2, "Забронювала. Ось маршрут: https://quietly.example/route/yaremche", "Booked. Here is the route: https://quietly.example/route/yaremche"),
        me(1, 9, 40, "Дякую! З мене кава і бензин", "Thanks! Coffee and petrol are on me", reactions = listOf("❤️" to "them")),
        photos(1, 21, 8, false, listOf("window"), uk = "Господиня надіслала вид на подвір’я", en = "The host sent a photo of the yard"),
        them(
            0, 12, 31,
            "Список, щоб нічого не забути:\n• теплі шкарпетки, по дві пари\n• ліхтарик, бо в селі ввечері темно\n• зарядки й перехідник\n• настілки\n• аптечка, я свою зібрала\n\nВ хатинці є рушники, посуд і дрова, їх не беремо.",
            "So we forget nothing:\n• warm socks, two pairs each\n• a torch, the village is dark at night\n• chargers and the adapter\n• board games\n• first aid kit, I packed mine\n\nThe cabin has towels, dishes and firewood, no need to bring those.",
        ),
        me(0, 12, 40, "Беру термос, настілки й ліхтарик", "I have the thermos, the games and the torch").apply {
            edited = at(0, 12, 42)
            old = "Беру термос і настілки" to "I have the thermos and the games"
        },
        them(0, 12, 41, "А каву?", "And the coffee?"),
        photos(0, 12, 58, true, listOf("coffee"), uk = "Вже протестував", en = "Already tested it", reactions = listOf("🔥" to "them", "😂" to "me")),
        them(0, 19, 20, "Тоді завтра о 12 біля метро", "Then tomorrow at 12 by the metro"),
        them(0, 19, 21, "Тільки не запізнюйся 🙂", "Just don’t be late 🙂"),
    )
    return Chat("olena", "Олена Кравець" to "Olena Kravets", "olena_k", 1, list, verified = true, unread = 2)
}

private fun taras() = Chat(
    "taras", "Тарас Білик" to "Taras Bilyk", "t_bilyk", 3,
    mutableListOf(
        them(3, 15, 2, "Потрібен підписаний договір до п’ятниці", "I need the signed contract by Friday"),
        Msg(
            "m${++count}", at(1, 11, 30), false, "Пункт 4.2 змінили, глянь" to "They changed clause 4.2, have a look",
            file = "Договір оренди, редакція 3.pdf" to "Lease agreement, revision 3.pdf", size = 1_800_000,
        ),
        me(1, 11, 47, "Бачу. Мене влаштовує", "I see it. Works for me"),
        Msg(
            "m${++count}", at(0, 18, 52), true, file = "Договір підписаний.pdf" to "Signed contract.pdf", size = 2_400_000,
            status = MessageStatus.SENDING, progress = 62,
        ),
        me(0, 18, 53, "Тримай, підписав обидві копії", "Here, I signed both copies").apply { status = MessageStatus.FAILED },
    ),
)

private fun marko() = Chat(
    "marko", "Марко" to "Marko", "marko_07", 5,
    mutableListOf(
        me(5, 22, 10, "Ти переїхав на новий телефон?", "Did you move to a new phone?"),
        them(5, 22, 14, "Планую на вихідних, старий ледь живий", "Planning to this weekend, the old one is barely alive"),
        note(0, 17, 35, Note.KEYS_CHANGED),
        them(0, 17, 36, "Привіт, це я. Старий телефон украли", "Hi, it’s me. My old phone was stolen"),
    ),
    stopped = true, unread = 1,
)

private val pool = listOf(
    "Ок, глянь тоді гілку з виправленням" to "Ok, check the branch with the fix", "Збірка зелена, можна зливати" to "The build is green, ready to merge",
    "Сервер впав на п’ять хвилин, уже підняв" to "The server was down for five minutes, it is back", "Подивлюсь після обіду" to "I will look after lunch",
    "Тести падають тільки на старій версії" to "The tests fail only on the old version", "Логи скинув у тікет" to "I put the logs in the ticket",
    "А чому таймаут 30 секунд?" to "Why is the timeout 30 seconds?", "Бо менше не вистачало на повільній мережі" to "Less was not enough on a slow network",
    "Зрозумів" to "Got it", "Давай завтра зранку" to "Let’s do it tomorrow morning", "Міграція пройшла, база на місці" to "The migration went through, the database is fine",
    "Перевір ще раз права на теку" to "Check the folder permissions again", "Готово" to "Done", "Клієнт просить темну тему" to "The client wants a dark theme",
    "Це не баг, так задумано" to "It is not a bug, it is by design", "Виправив, перезапусти сервер" to "Fixed, restart the server",
)

private fun maksym(): Chat {
    val list = ArrayList<Msg>()
    var s = 7
    for (i in 0 until 260) {
        s = (s * 73 + 41) % 997
        val minutes = (i + 4) % 22 * 26 + s % 9
        list += Msg("m${++count}", at((259 - i) / 22, 9, 0) + minutes * 60_000L, s % 5 < 2, pool[s % pool.size])
    }
    list += them(0, 16, 40, "Сервер оновив, перевір, як буде час", "I updated the server, check when you can")
    return Chat("maksym", "Максим Дорош" to "Maksym Dorosh", "mdorosh", 4, list, muted = true, unread = 14)
}

private fun sofia() = Chat(
    "sofia", "Софія" to "Sofia", "sofia_photo", 2,
    mutableListOf(
        photos(1, 18, 3, false, listOf("town", "door", "coast", "sails", "island"), uk = "Найкращі з літа", en = "The best ones from summer"),
        me(1, 18, 20, "Третя просто листівка", "The third one is a postcard", reactions = listOf("❤️" to "them")),
        photos(1, 18, 22, false, listOf("lighthouse")),
        note(0, 14, 1, Note.DEVICE_ADDED),
        photos(0, 14, 2, false, listOf("parrots"), onServer = 3_100_000),
        me(0, 14, 5, "😍", "😍"),
    ),
    draft = "Скинь оригінал третьої, будь" to "Send me the original of the third, pl",
)

private fun nazar() = Chat(
    "nazar", "Назар" to "Nazar", "nazar_v", 6,
    mutableListOf(
        me(0, 8, 15, "З днем народження! 🎉", "Happy birthday! 🎉"),
        them(0, 8, 31, "Дякую! В суботу збираємось у мене", "Thank you! We are meeting at mine on Saturday"),
    ),
    verified = true,
)

private fun iryna() = Chat(
    "iryna", "Ірина Савчук" to "Iryna Savchuk", "iryna_s", 7,
    mutableListOf(
        them(6, 10, 2, "Кіт знову спить на клавіатурі", "The cat is asleep on the keyboard again"),
        photos(6, 10, 3, false, listOf("cat")),
        me(6, 10, 9, "", "").apply { deleted = true },
        me(6, 10, 10, "Не той чат, вибач 🙈", "Wrong chat, sorry 🙈"),
        Msg("m${++count}", at(6, 10, 12), false, unreadable = true),
    ),
)

private fun yulia() = Chat(
    "yulia", "Юля" to "Yulia", "yulia_m", 1,
    mutableListOf(note(10, 18, 40, Note.KEYS_CHANGED_UNVERIFIED), them(9, 13, 0, "Передала книжки через Софію", "I passed the books on with Sofia")),
)

private fun andrii() = Chat(
    "andrii", "andrii_velo" to "andrii_velo", "andrii_velo", 4,
    mutableListOf(them(0, 16, 2, "Добрий день. Це Андрій із майстерні, ваш велосипед готовий", "Hello. This is Andrii from the workshop, your bike is ready")),
    request = true,
)

/** Somebody who has not accepted yet. */
fun roman(greeted: Boolean = true) = Chat(
    "roman", "roman_h" to "roman_h", "roman_h", 6,
    mutableListOf(note(0, 19, 22, Note.WAITING_FOR_ACCEPT)).apply {
        if (greeted) {
            add(me(0, 19, 23, "Привіт! Це Денис, твій нік мені дав Тарас", "Hi! This is Denys, Taras gave me your username").apply { status = MessageStatus.SENT })
        }
    },
    waiting = true,
)
