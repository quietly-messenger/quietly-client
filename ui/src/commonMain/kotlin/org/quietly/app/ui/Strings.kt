package org.quietly.app.ui

/**
 * Every text of the app in Ukrainian and English, side by side, so that a missing or outdated translation is seen in
 * review and the language can change while the app runs.
 */
@Suppress("PropertyName", "TooManyFunctions")
class Strings(val english: Boolean) {
    private fun t(uk: String, en: String) = if (english) en else uk

    /** Ukrainian has three forms: 1, 2–4 and the rest. */
    private fun n(count: Int, one: String, few: String, many: String, enOne: String, enMany: String): String {
        if (english) return if (count == 1) enOne else enMany
        val last = count % 10
        val lastTwo = count % 100
        return when {
            last == 1 && lastTwo != 11 -> one
            last in 2..4 && lastTwo !in 12..14 -> few
            else -> many
        }
    }

    // ---- shared ----
    val back = t("Назад", "Back")
    val close = t("Закрити", "Close")
    val cancel = t("Скасувати", "Cancel")
    val next = t("Далі", "Next")
    val done = t("Готово", "Done")
    val save = t("Зберегти", "Save")
    val change = t("Змінити", "Change")
    val turnOff = t("Вимкнути", "Turn off")
    val delete = t("Видалити", "Delete")
    val copy = t("Копіювати", "Copy")
    val copied = t("Скопійовано", "Copied")
    val show = t("Показати", "Show")
    val hide = t("Сховати", "Hide")
    val undo = t("Повернути", "Undo")
    val retry = t("Повторити", "Try again")
    val you = t("Ти", "You")
    val youPrefix = t("Ти: ", "You: ")
    val photo = t("Фото", "Photo")
    val photos = t("Фото", "Photos")
    val file = t("Файл", "File")
    fun photoCount(count: Int) = if (english) "$count photos" else "$count фото"
    fun size(bytes: Long): String {
        val mb = bytes / 1_000_000.0
        if (mb >= 0.1) {
            val tenths = (mb * 10).toLong().let { if (mb * 10 - it >= 0.5) it + 1 else it }
            return "${tenths / 10}${if (english) "." else ","}${tenths % 10} ${t("МБ", "MB")}"
        }
        return "${maxOf(1, bytes / 1000)} ${t("КБ", "KB")}"
    }
    val testBuild = t("HTTP, тестова збірка", "HTTP, test build")

    // ---- dates ----
    private val weekdays = if (english) {
        listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    } else {
        listOf("Понеділок", "Вівторок", "Середа", "Четвер", "Пʼятниця", "Субота", "Неділя")
    }
    private val weekdaysShort = if (english) listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun") else listOf("пн", "вт", "ср", "чт", "пт", "сб", "нд")
    private val months = if (english) {
        listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    } else {
        listOf("січня", "лютого", "березня", "квітня", "травня", "червня", "липня", "серпня", "вересня", "жовтня", "листопада", "грудня")
    }
    private val monthsShort = if (english) {
        listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sept", "Oct", "Nov", "Dec")
    } else {
        listOf("січ.", "лют.", "бер.", "квіт.", "трав.", "черв.", "лип.", "серп.", "вер.", "жовт.", "лист.", "груд.")
    }
    val today = t("Сьогодні", "Today")
    val yesterday = t("Вчора", "Yesterday")
    fun time(at: Moment) = "${at.hour.toString().padStart(2, '0')}:${at.minute.toString().padStart(2, '0')}"
    fun date(at: Moment, withYear: Boolean = false) = "${at.day} ${months[at.month - 1]}" + if (withYear) " ${at.year}" else ""

    /** For the label between two days of a chat. */
    fun day(at: Moment, now: Moment): String = when (val ago = now.epochDay - at.epochDay) {
        0L -> today
        1L -> yesterday
        in 2..6 -> weekdays[at.weekday - 1]
        else -> if (ago < 0) date(at) else date(at, withYear = at.year != now.year)
    }

    /** For a row of a list: the time today, then the weekday, then the date. */
    fun short(at: Moment, now: Moment): String = when (now.epochDay - at.epochDay) {
        0L -> time(at)
        in 1..6 -> weekdaysShort[at.weekday - 1]
        else -> if (at.year == now.year) {
            "${at.day} ${monthsShort[at.month - 1]}"
        } else {
            "${at.day.toString().padStart(2, '0')}.${at.month.toString().padStart(2, '0')}.${at.year}"
        }
    }
    fun dayAndTime(at: Moment, now: Moment) = "${day(at, now)}, ${time(at)}"

    // ---- list of chats ----
    val search = t("Пошук", "Search")
    val lockNow = t("Заблокувати", "Lock")
    val newChat = t("Новий чат", "New chat")
    val requests = t("Запити", "Requests")
    val draft = t("Чернетка:", "Draft:")
    val offline = t("Немає мережі. Повідомлення підуть, щойно вона з’явиться.", "No network. Messages will go out once it is back.")
    val connecting = t("З’єднуюся…", "Connecting…")
    val emptyTitle = t("Тут будуть твої чати", "Your chats will be here")
    val emptyText = t(
        "Знайди друга за ніком або покажи свій QR. Телефон і пошта не потрібні.",
        "Find a friend by username or show your QR. No phone number or email needed.",
    )
    val restoredTitle = t("Твій нік знову з тобою", "Your username is back")
    val restoredText = t(
        "Чати й контакти лишились на старому пристрої. Знайди друзів за ніком, вони впізнають тебе за тим самим акаунтом.",
        "Chats and contacts stayed on the old device. Find your friends by username, they will see the same account.",
    )
    val keptText = t(
        "Контакти надійдуть із пристроїв, які лишились. Старі повідомлення сюди не перенесуться.",
        "Your contacts will arrive from the devices you kept. Old messages do not move here.",
    )
    val joinedTitle = t("Комп’ютер прив’язано", "This computer is linked")
    val joinedText = t(
        "Контакти вже тут. Нові повідомлення приходитимуть і сюди, а старі лишаються на телефоні.",
        "Your contacts are here. New messages will arrive here too, and old ones stay on the phone.",
    )
    val addContact = t("Додати контакт", "Add a contact")
    val myQr = t("Мій QR", "My QR")
    val codeNotSaved = t("Код відновлення ще не записано", "Your recovery code is not written down yet")
    fun deviceLinked(name: String, at: Moment, now: Moment): String {
        val whenUk = if (at.epochDay == now.epochDay) "сьогодні о ${time(at)}" else "${date(at)} о ${time(at)}"
        val whenEn = if (at.epochDay == now.epochDay) "today at ${time(at)}" else "on ${date(at)} at ${time(at)}"
        return t("Прив’язано «$name», $whenUk. Не твій? Відв’яжи.", "“$name” was linked $whenEn. Not yours? Remove it.")
    }
    val requestsHint = t(
        "Ці люди ще не у твоїх контактах. Вони можуть писати лише текст і не дізнаються, що ти його прочитаєш.",
        "These people are not in your contacts yet. They can only send text and will not know that you read it.",
    )
    val noRequests = t("Нових запитів немає", "No new requests")
    fun pickChat(keys: String) = t("Вибери чат або натисни $keys", "Pick a chat or press $keys")

    // ---- search ----
    val searchHint = t("Імена, повідомлення, файли", "Names, messages, files")
    val clear = t("Очистити", "Clear")
    val filterAll = t("Усе", "All")
    val filterFiles = t("Файли", "Files")
    val filterLinks = t("Посилання", "Links")
    val recent = t("Недавні", "Recent")
    val searchIsLocal = t(
        "Пошук працює лише на цьому пристрої. Сервер не бачить, що ти шукаєш.",
        "Search runs on this device only. The server does not see what you look for.",
    )
    val chats = t("Чати", "Chats")
    fun messageCount(c: Int) = "$c " + n(c, "повідомлення", "повідомлення", "повідомлень", "message", "messages")
    fun fileCount(c: Int) = "$c " + n(c, "файл", "файли", "файлів", "file", "files")
    val nothingFound = t("Нічого не знайшлося", "Nothing found")
    fun nothingFor(q: String) = t(
        "За запитом «$q» немає ні чатів, ні повідомлень. Спробуй коротше слово.",
        "No chats or messages match “$q”. Try a shorter word.",
    )
    val nothingYet = t("Тут поки порожньо", "Nothing here yet")
    val searchInChat = t("Пошук у чаті", "Search in chat")
    val closeSearch = t("Закрити пошук", "Close search")
    fun hitOf(i: Int, total: Int) = t("$i з $total", "$i of $total")
    val noMatches = t("Збігів немає", "No matches")
    val typeToSearch = t("Введи слово для пошуку", "Type a word to search")
    val older = t("Старіше", "Older")
    val newer = t("Новіше", "Newer")

    // ---- conversation ----
    val messageHint = t("Повідомлення", "Message")
    val attach = t("Додати файл", "Attach a file")
    val emoji = t("Емодзі", "Emoji")
    val send = t("Надіслати", "Send")
    val sendPhoto = t("Надіслати фото", "Send a photo")
    val saveEdit = t("Зберегти зміни", "Save changes")
    val editing = t("Редагування", "Editing")
    val replyToSelf = t("Відповідь собі", "Reply to yourself")
    fun replyTo(name: String) = t("Відповідь $name", "Reply to $name")
    val newMessages = t("Нові повідомлення", "New messages")
    val toLatest = t("До останнього", "To the latest")
    val edited = t("змінено", "edited")
    val messageDeleted = t("Повідомлення видалено", "Message deleted")
    val couldNotDecryptShort = t("Не вдалося розшифрувати", "Could not decrypt")
    val couldNotDecrypt = t(
        "Не вдалося розшифрувати це повідомлення. Попроси надіслати його ще раз.",
        "This message could not be decrypted. Ask them to send it again.",
    )
    val newerVersionNeeded = t("Це повідомлення покаже лише новіша версія Quietly.", "Only a newer version of Quietly can show this message.")
    val readMore = t("Читати далі", "Read more")
    val notSentRetry = t("Не надіслано. Повторити", "Not sent. Try again")
    val cancelSending = t("Скасувати надсилання", "Cancel sending")
    val sendingCancelled = t("Надсилання скасовано", "Sending cancelled")
    fun until(at: Moment) = t("до ${date(at)}", "until ${date(at)}")
    val expired = t("Фото вже немає на сервері", "The photo is no longer on the server")
    fun progressOf(percent: Int, size: String) = t("$percent% з $size", "$percent% of $size")
    val statusWaiting = t("Чекає на відправку", "Waiting to send")
    val statusSending = t("Надсилається", "Sending")
    val statusSent = t("Надіслано", "Sent")
    val statusDelivered = t("Доставлено", "Delivered")
    val statusFailed = t("Не надіслано", "Not sent")
    val verifiedShort = t("Код звірено", "Verified")
    val keyChangedShort = t("Код безпеки змінився", "Safety number changed")
    val chatMenu = t("Меню чату", "Chat menu")
    val profile = t("Профіль", "Profile")
    val mute = t("Вимкнути звук", "Mute")
    val unmute = t("Увімкнути звук", "Unmute")
    val clearChat = t("Очистити чат", "Clear chat")
    val clearChatAsk = t("Очистити чат?", "Clear this chat?")
    val clearChatText = t(
        "Усі повідомлення й фото зникнуть у тебе. У співрозмовника вони залишаться.",
        "All messages and photos disappear on your side. The other person keeps theirs.",
    )
    val block = t("Заблокувати", "Block")
    val blockAsk = t("Заблокувати контакт?", "Block this contact?")
    val blockText = t(
        "Людина не дізнається про це. Її нові повідомлення зникатимуть без сповіщення.",
        "They will not be told. Their new messages are dropped without a notification.",
    )
    val unblock = t("Розблокувати", "Unblock")
    val blockedTitle = t("Контакт заблоковано", "Contact blocked")
    val blockedText = t("Нові повідомлення від цієї людини не з’являться.", "New messages from this person will not appear.")
    fun acceptAsk(name: String) = t("Написати $name?", "Reply to $name?")
    val acceptText = t(
        "Поки не приймеш запит, звідси приходить лише текст, без фото, файлів і посилань.",
        "Until you accept, only text comes through: no photos, files or links.",
    )
    val accept = t("Прийняти", "Accept")
    val photosWhenAccepted = t("Фото можна буде надіслати, коли запит приймуть", "You can send photos once the request is accepted")
    fun keyStopTitle(name: String) = t("Перш ніж писати, переконайся, що це $name", "Before you write, make sure this is $name")
    val keyStopText = t(
        "Раніше ви звірили код, а тепер він інший. Подзвони цій людині або звірте код при зустрічі.",
        "You verified the code before, and now it is different. Call them or compare the code in person.",
    )
    val compareCode = t("Звірити код", "Compare the code")
    val writeAnyway = t("Писати без звірки", "Write anyway")
    val writeAnywayAsk = t("Писати без звірки?", "Write without comparing?")
    val writeAnywayText = t(
        "Можливо, телефон украли й акаунт скинуто. Але так само виглядає і спроба читати вашу розмову. Спершу краще подзвонити.",
        "Perhaps the phone was stolen and the account was reset. An attempt to read your chat looks exactly the same. It is better to call first.",
    )

    // Lines in a chat. The name stands between the two parts and is bold.
    val noteKeyChanged = t(
        ": код безпеки змінився. Так буває, коли акаунт скидають, наприклад після крадіжки телефона.",
        "’s safety number changed. This happens when an account is reset, for example after a stolen phone.",
    )
    val noteKeyChangedUnverified = t(": новий код безпеки. Раніше ви його не звіряли.", ": new safety number. You had not compared it before.")
    val noteDevice = t(": новий пристрій. Код безпеки той самий.", ": a new device. The safety number is the same.")
    val noteKeysAccepted = t("Нові ключі прийнято. Звір код, коли побачитесь.", "New keys accepted. Compare the code when you meet.")
    val noteVerified = t("Код безпеки звірено.", "Safety number verified.")
    val noteWaitBefore = t("Спершу можна надсилати лише текст. Фото й файли відкриються, коли ", "At first you can only send text. Photos and files open once ")
    val noteWaitAfter = t(" прийме запит.", " accepts the request.")
    val noteAccepted = t(" приймає твої повідомлення. Тепер можна надсилати фото й файли.", " accepted. You can send photos and files now.")

    // actions
    val reactions = t("Реакції", "Reactions")
    val react = t("Реакція", "React")
    val moreEmoji = t("Інші емодзі", "More emoji")
    val more = t("Ще", "More")
    val reply = t("Відповісти", "Reply")
    val savePhoto = t("Зберегти фото", "Save photo")
    val saveFile = t("Зберегти файл", "Save file")
    val saved = t("Збережено", "Saved")
    val savedToGallery = t("Збережено в галерею", "Saved to the gallery")
    val details = t("Докладно", "Details")
    val deleteAsk = t("Видалити повідомлення?", "Delete this message?")
    val deleteOwnText = t(
        "«Для обох» надсилає прохання стерти повідомлення на іншому пристрої. Якщо його вже прочитали або зняли на фото, це не скасувати.",
        "“For both” asks the other device to erase the message. If it was already read or photographed, that cannot be undone.",
    )
    val deleteOtherText = t("Повідомлення зникне тільки на твоїх пристроях.", "The message disappears only on your devices.")
    val deleteForBoth = t("Видалити для обох", "Delete for both")
    val deleteForMe = t("Видалити в мене", "Delete for me")
    val deletedForMe = t("Видалено в тебе", "Deleted for you")
    val aboutMessage = t("Про повідомлення", "Message details")
    val written = t("Написано", "Written")
    val status = t("Статус", "Status")
    val changed = t("Змінено", "Edited")
    val before = t("Було", "Before")
    val standardQuality = t("стандартна якість", "standard quality")
    val detailsOwn = t(
        "«Доставлено» з’являється, коли співрозмовник розблокує Quietly. Чи повідомлення прочитали, застосунок не показує.",
        "“Delivered” appears once the other person unlocks Quietly. The app does not show whether it was read.",
    )
    val detailsOther = t(
        "Зашифровано наскрізно. Сервер не знає, хто його надіслав.",
        "End-to-end encrypted. The server does not know who sent it.",
    )

    // ---- photos ----
    val camera = t("Камера", "Camera")
    val takePhoto = t("Зняти фото", "Take a photo")
    val removePhoto = t("Прибрати це фото", "Remove this photo")
    val caption = t("Підпис", "Caption")
    val metadataRemoved = t("Геодані й модель камери не надсилаються", "Location and camera details are not sent")
    val metadataKept = t("Надішлеться файлом разом із геоданими й моделлю камери", "Sent as a file, with location and camera details inside")
    fun asPhoto(size: String) = t("Фото, $size", "Photo, $size")
    fun asFile(size: String) = t("Файл, $size", "File, $size")
    val dropToSend = t("Відпусти, щоб надіслати", "Drop to send")
    val openPhoto = t("Відкрити фото", "Open photo")
    val linkWarning = t("Відкрити посилання?", "Open this link?")
    val openLink = t("Відкрити", "Open")

    // ---- contact ----
    val rename = t("Змінити ім’я", "Rename")
    val contactName = t("Ім’я в контактах", "Contact name")
    val contactNameHint = t("Бачиш його тільки ти.", "Only you see it.")
    val safetyNumber = t("Код безпеки", "Safety number")
    val keysChangedCompare = t("Ключі змінились, звір код", "Keys changed, compare the code")
    fun verifiedOn(at: Moment) = t("Звірено ${date(at)}", "Verified on ${date(at)}")
    val notVerified = t("Ще не звірено", "Not verified yet")
    val notifications = t("Сповіщення", "Notifications")
    val onlyYours = t("Лише в тебе", "Only on your side")
    val verifyText = t(
        "Відкрийте цей екран на обох телефонах. Якщо числа в тебе й у співрозмовника однакові, між вами нікого немає.",
        "Open this screen on both phones. If the numbers match, nobody is between you.",
    )
    val scanCode = t("Сканувати код", "Scan the code")
    val numbersMatch = t("Числа збігаються", "The numbers match")
    val clearVerification = t("Скасувати позначку", "Clear verification")
    val codeDiffers = t("Це інший код безпеки. Не пиши нічого важливого, доки не з’ясуєте чому.", "This is a different safety number. Do not write anything important until you know why.")
    val friendUsername = t("Нік друга", "Friend’s username")
    val friendUsernameHint = t(
        "Нік треба ввести повністю. Підказок немає, щоб ніхто не міг перебирати користувачів.",
        "Type the whole username. There are no suggestions, so nobody can browse users.",
    )
    val scanFriend = t("Сканувати QR друга", "Scan a friend’s QR")
    val scanFriendHint = t("Код безпеки звіриться одразу", "The safety number is verified at once")
    val showMyQr = t("Показати мій QR", "Show my QR")
    fun lookingFor(user: String) = t("Шукаю @$user…", "Looking for @$user…")
    val write = t("Написати", "Message")
    fun noSuchUser(user: String) = t(
        "Користувача @$user немає на цьому сервері. Перевір, чи немає помилки.",
        "There is no @$user on this server. Check the spelling.",
    )
    val thatIsYou = t("Це твій власний нік", "This is your own username")
    val myQrText = t(
        "Друг сканує код, і ви одразу в контактах зі звіреним кодом безпеки.",
        "Your friend scans this and you are in contacts with the safety number already verified.",
    )
    val copyUsername = t("Копіювати нік", "Copy username")
    val usernameCopied = t("Нік скопійовано", "Username copied")
    val codeNotCurrent = t("Код не підходить", "The code does not fit")
    val codeNotCurrentText = t("Цей код старий або належить комусь іншому. Попроси показати код, який Quietly показує зараз.", "This code is old or belongs to somebody else. Ask for the code that Quietly shows now.")
    val notQuietlyCode = t("Це не код Quietly", "This is not a Quietly code")

    // ---- settings ----
    val settings = t("Налаштування", "Settings")
    val security = t("Безпека", "Security")
    val securityPhone = t("PIN, відбиток, код відновлення", "PIN, fingerprint, recovery code")
    val securityDesktop = t("Фраза-пароль, PIN, автоблокування", "Passphrase, PIN, auto-lock")
    val devices = t("Пристрої", "Devices")
    val devicesPhone = t("Цей телефон", "This phone")
    val devicesPhoneAndComputer = t("Цей телефон і комп’ютер", "This phone and a computer")
    val devicesDesktop = t("Телефон і цей комп’ютер", "Phone and this computer")
    val devicesDesktopOnly = t("Цей комп’ютер", "This computer")
    val appearance = t("Вигляд", "Appearance")
    val appearanceHint = t("Тема, розмір тексту, мова", "Theme, text size, language")
    val shortcuts = t("Клавіші", "Keyboard shortcuts")
    val deleteAccount = t("Видалити акаунт", "Delete account")
    val deleteAccountHint = t("Назавжди, на всіх пристроях і на сервері", "For good, on all devices and the server")
    val deleteAccountAsk = t("Видалити акаунт назавжди?", "Delete the account for good?")
    val deleteAccountText = t(
        "Нік, ключі й чати зникнуть з усіх твоїх пристроїв і з сервера. Нік більше ніхто не зможе зайняти, навіть ти. Код відновлення теж перестане діяти.",
        "Your username, keys and chats disappear from all your devices and the server. Nobody can take the username again, not even you. The recovery code stops working too.",
    )
    val now = t("зараз", "now")
    val newMessage = t("Нове повідомлення", "New message")
    val notificationsHint = t(
        "Так виглядає кожне сповіщення. Ім’я й текст не показуються ніколи, навіть на розблокованому телефоні.",
        "Every notification looks like this. Names and text are never shown, even on an unlocked phone.",
    )
    val notificationsHintDesktop = t(
        "Так виглядає кожне сповіщення. Ім’я й текст не показуються ніколи.",
        "Every notification looks like this. Names and text are never shown.",
    )
    val sound = t("Звук і вібрація", "Sound and vibration")
    val soundHint = t("Налаштування Android", "Android settings")
    val delivery = t("Доставка у фоні", "Background delivery")
    val deliveryText = t("Обидва способи показують лише «Нове повідомлення».", "Both ways only ever show “New message”.")
    val ownConnectionLong = t("Власне з’єднання, без сервісів Google", "Own connection, without Google services")
    val ownConnection = t("Власне з’єднання", "Own connection")
    val ownConnectionHint = t(
        "Працює завжди, бере трохи більше батареї й тримає тихе сповіщення",
        "Always works, uses a little more battery and keeps a silent notification",
    )
    val noPushApp = t("На телефоні немає застосунку UnifiedPush", "There is no UnifiedPush app on this phone")
    val waiting = t("Чекає на повідомлення", "Waiting for messages")
    val connectionChannel = t("З’єднання", "Connection")
    val messagesChannel = t("Повідомлення", "Messages")
    val cameraRefused = t("Дозволь доступ до камери в налаштуваннях телефона", "Allow the camera in the phone’s settings")
    val scanHint = t("Наведи камеру на QR-код", "Point the camera at the QR code")
    val fingerTitle = t("Розблокувати Quietly", "Unlock Quietly")
    val batteryTitle = t("Сповіщення без запізнень", "Notifications on time")
    val batteryText = t(
        "Android зупиняє з’єднання застосунків, щоб берегти батарею, і повідомлення можуть запізнюватись на години. Дозволь Quietly працювати у фоні без обмежень. Сповіщення й далі показують лише «Нове повідомлення».",
        "Android stops the connections of apps to save battery, and messages can be hours late. Let Quietly run in the background without limits. Notifications still only ever show “New message”.",
    )
    val batteryRow = t("Android може затримувати сповіщення", "Android may delay notifications")
    val batteryHint = t("Дозволити роботу у фоні без обмежень", "Allow running in the background without limits")
    val allow = t("Дозволити", "Allow")
    val unifiedPushHint = t(
        "Найощадніше, потрібен окремий застосунок, наприклад ntfy",
        "Saves the most battery, needs a separate app such as ntfy",
    )
    val theme = t("Тема", "Theme")
    val themeSystem = t("Як у системі", "System")
    val themeLight = t("Світла", "Light")
    val themeDark = t("Темна", "Dark")
    val textSize = t("Розмір тексту", "Text size")
    val textDefault = t("Звичайний", "Default")
    val textLarge = t("Великий", "Large")
    val textLargest = t("Найбільший", "Largest")
    val language = t("Мова", "Language")
    val keys: List<Pair<String, String>> = listOf(
        "Ctrl+F" to t("Пошук у всіх чатах", "Search all chats"),
        "Ctrl+Shift+F" to t("Пошук у цьому чаті", "Search this chat"),
        "Ctrl+N" to t("Новий чат", "New chat"),
        "Alt+↑ / Alt+↓" to t("Попередній або наступний чат", "Previous or next chat"),
        "Enter" to t("Надіслати", "Send"),
        "Shift+Enter" to t("Новий рядок", "New line"),
        "↑" to t("Змінити останнє своє повідомлення", "Edit your last message"),
        "Ctrl+U" to t("Додати фото чи файл", "Attach a photo or file"),
        "Ctrl+V" to t("Вставити фото з буфера", "Paste a photo"),
        "Shift+F10" to t("Дії з повідомленням у фокусі", "Actions for the focused message"),
        "Ctrl+L" to t("Заблокувати Quietly", "Lock Quietly"),
        "Esc" to t("Закрити або скасувати", "Close or cancel"),
    )

    // ---- security settings ----
    val unlocking = t("Вхід", "Unlocking")
    val changePassphrase = t("Змінити фразу-пароль", "Change passphrase")
    val changePassphraseHint = t("Потрібна на старті. Тільки вона захищає вкрадений диск", "Needed at start. It alone protects a stolen disk")
    val changePin = t("Змінити PIN", "Change PIN")
    val changePinDesktop = t(
        "Для застосунку, який уже працює. Після 5 помилок потрібна фраза",
        "For the running app. After 5 wrong tries the passphrase is needed",
    )
    val changePinPhone = t("Окремий від PIN телефона, можна з літерами", "Separate from the phone’s PIN, letters are allowed")
    val fingerprint = t("Відбиток пальця", "Fingerprint")
    val fingerprintShort = t("Відбиток", "Fingerprint")
    val fingerprintHint = t(
        "Швидше, але прикласти палець можуть змусити. На деяких телефонах сюди входить і обличчя",
        "Faster, but you can be forced to use it. On some phones this includes the face",
    )
    val autoLock = t("Автоблокування", "Auto-lock")
    val autoLockOptions = listOf(
        t("Одразу після виходу", "As soon as you leave"),
        t("Через 1 хвилину", "After 1 minute"),
        t("Через 5 хвилин", "After 5 minutes"),
        t("Через 15 хвилин", "After 15 minutes"),
        t("Через годину", "After an hour"),
    )
    val wipeAfterTen = t("Стерти після 10 помилок", "Erase after 10 wrong tries")
    val wipeAfterTenOn = t("Паузи між спробами ростуть до 3 годин", "Waits between tries grow to 3 hours")
    val wipeAfterTenOff = t("Вимкнено. Після кожної помилки пауза 3 години", "Off. Each wrong try then costs 3 hours")
    val countSoftware = t(
        "Цей телефон не вміє рахувати спроби апаратно. Від того, хто зламає його систему, захистить довгий PIN або PIN з літерами.",
        "This phone cannot count tries in hardware. Against someone who breaks into its system, use a long PIN or one with letters.",
    )
    val countHardware = t("Спроби рахує захищений чип цього телефона.", "This phone’s secure chip counts the tries.")
    val ifPhoneLost = t("Якщо втратиш телефон", "If you lose the phone")
    val ifComputerLost = t("Якщо втратиш комп’ютер", "If you lose the computer")
    val recoveryCode = t("Код відновлення", "Recovery code")
    val recoveryCodeHint = t("Поверне нік на новому телефоні", "Brings your username back on a new phone")
    val notWrittenYet = t("Ще не записано", "Not written down yet")
    val ifForced = t("На випадок примусу", "If you are forced")
    val duressPin = t("PIN для стирання", "Duress PIN")
    val duressHintDesktop = t(
        "І фраза для старту. Стирають Quietly на цьому комп’ютері",
        "And a passphrase for the start. They erase Quietly on this computer",
    )
    val duressHintPhone = t("Стирає Quietly на цьому пристрої", "Erases Quietly on this device")
    val screen = t("Екран", "Screen")
    val hideContents = t("Ховати вміст", "Hide contents")
    val hideContentsHint = t("Знімки екрана вимкнено, у списку недавніх порожньо", "Screenshots are off and recent apps show a blank card")

    val duressIntroDesktop = t(
        "Якщо тебе змушують відкрити Quietly, введи на старті фразу для стирання, а в запущеному застосунку PIN для стирання. Усе зникне без запитань.",
        "If someone makes you open Quietly, enter the duress passphrase at start or the duress PIN in the running app. Everything is erased without a question.",
    )
    val duressIntroPhone = t(
        "Якщо тебе змушують розблокувати Quietly, введи цей PIN замість звичайного. Усе зникне без запитань, і повернути повідомлення буде неможливо.",
        "If someone makes you unlock Quietly, enter this PIN instead of the usual one. Everything is erased without a question, and the messages cannot be brought back.",
    )
    val duressErased = t("Зникне на цьому пристрої", "Erased on this device")
    val duressErasedText = t(
        "Увесь профіль: нік, сервер, ключі й налаштування, а також чати, фото й контакти",
        "The whole profile: username, server, keys and settings, plus chats, photos and contacts",
    )
    val duressCode = t("Нік поверне лише код відновлення", "Only the recovery code brings the username back")
    val duressCodeText = t("Без нього новий телефон до цього акаунта вже не під’єднати", "Without it no new phone can join this account")
    val duressStays = t("Залишиться деінде", "Stays elsewhere")
    val duressStaysMain = t(
        "Пристрої співрозмовників і копії диска, зроблені раніше: їх відкриє стара фраза",
        "Other people’s devices and earlier copies of this disk, which the old passphrase still opens",
    )
    val duressStaysDesktop = t(
        "Твій телефон, пристрої співрозмовників і копії диска, зроблені раніше: їх відкриє стара фраза",
        "Your phone, other people’s devices and earlier copies of this disk, which the old passphrase still opens",
    )
    val duressStaysPhone = t(
        "Прив’язані комп’ютери, пристрої співрозмовників і фото, збережені в галерею",
        "Linked computers, other people’s devices and photos saved to the gallery",
    )
    val duressHidden = t(
        "Екран блокування не показує, що такий PIN існує. Після стирання відкриється вітальний екран. Уважна людина може здогадатись, що сталося, але прочитати вже нічого не зможе.",
        "The lock screen gives no hint that this PIN exists. After erasing, the welcome screen opens. An attentive person may guess what happened, but there is nothing left to read.",
    )
    val duressWaits = t("Під час паузи після помилок цей PIN теж чекає.", "During a wait after wrong tries this PIN has to wait too.")
    val duressFingerprintBold = t("Увімкнено відбиток.", "Fingerprint is on.")
    val duressFingerprint = t(
        " Він завжди відкриває Quietly і стерти нічого не може. Для захисту від примусу вимкни його.",
        " It always opens Quietly and cannot erase anything. Turn it off to be protected from force.",
    )
    val duressSetUp = t("Зрозуміло, встановити", "I understand, set it up")
    val duressOff = t("PIN для стирання вимкнено", "Duress PIN is off")
    val duressIsSetDesktop = t("Фразу й PIN для стирання встановлено", "Duress passphrase and PIN are set")
    val duressIsSet = t("PIN для стирання встановлено", "Duress PIN is set")

    // ---- PIN ----
    val pinEnter = t("Введи PIN", "Enter your PIN")
    val pinCreate = t("Придумай PIN", "Create a PIN")
    val pinCreateText = t("Від 6 символів, можна кілька слів", "6 characters or more, several words are fine")
    val pinCreateDigits = t("Від 6 цифр, не такий, як у телефона", "6 digits or more, different from your phone’s PIN")
    val pinRepeat = t("Повтори PIN", "Repeat the PIN")
    val pinCurrent = t("Введи поточний PIN", "Enter your current PIN")
    val pinBeforeLink = t("Його питаємо перед кожною прив’язкою", "It is asked before every linking")
    val pinDuressNew = t("Новий PIN для стирання", "New duress PIN")
    val pinDuressText = t("Не схожий на звичайний, теж з літерами", "Unlike your usual one, also with letters")
    val pinDuressDigits = t("Має відрізнятись від звичайного щонайменше трьома цифрами", "At least three digits must differ from your usual PIN")
    val pinDuressRepeat = t("Повтори PIN для стирання", "Repeat the duress PIN")
    val unlockingNow = t("Розблоковую…", "Unlocking…")
    val nextTryIn = t("Наступна спроба через", "Next try in")
    val lastTry = t("Остання спроба. Після помилки Quietly зітре все на цьому пристрої.", "Last try. After another mistake Quietly erases everything on this device.")
    fun triesLeft(c: Int) = t(
        "${n(c, "Лишилась", "Лишилось", "Лишилось", "", "")} $c ${n(c, "спроба", "спроби", "спроб", "", "")}, потім Quietly зітре все на цьому пристрої.",
        "$c tries left, then Quietly erases everything on this device.",
    )
    val unlock = t("Розблокувати", "Unlock")
    val digitsOnly = t("Лише цифри", "Digits only")
    val pinWithLetters = t("PIN з літерами", "PIN with letters")
    val deleteDigit = t("Стерти цифру", "Delete digit")
    fun digitsEntered(c: Int) = t("Введено цифр: $c", "Digits entered: $c")
    val wrongPin = t("Неправильний PIN", "Wrong PIN")
    val lockedAfterThree = t("Три помилки поспіль, тому Quietly заблоковано", "Three mistakes in a row, so Quietly is locked")
    val pinTooShortText = t("Замало. Потрібно від 6 символів.", "Too short. Use 6 characters or more.")
    val pinTooShortDigits = t("Потрібно від 6 цифр", "Use 6 digits or more")
    val pinWeak = t("Такий PIN вгадають за кілька спроб. Вибери інший.", "This PIN is guessed in a few tries. Choose another.")
    val pinIsDuress = t("Це твій PIN для стирання. Вибери інший.", "This is your duress PIN. Choose another.")
    val pinNoMatch = t("PIN не збігається, спробуй ще раз", "The PINs do not match, try again")
    val pinChanged = t("PIN змінено", "PIN changed")
    val pinTooClose = t("Занадто схожий на звичайний PIN. Одна помилка, і все зітреться.", "Too close to your usual PIN. One slip would erase everything.")

    // ---- passphrase ----
    val passphrase = t("Фраза-пароль", "Passphrase")
    val phraseEnter = t("Введи фразу-пароль", "Enter your passphrase")
    val phraseEnterText = t("Вона потрібна щоразу, коли Quietly запускається", "It is needed every time Quietly starts")
    val phraseAfterFive = t("PIN введено неправильно 5 разів, тепер потрібна фраза", "The PIN was wrong 5 times, so the passphrase is needed")
    val phraseCreate = t("Придумай фразу-пароль", "Create a passphrase")
    val phraseCreateText = t(
        "Тільки вона захищає листування, якщо вкрадуть диск. Від 12 символів.",
        "It alone protects your messages if the disk is stolen. 12 characters or more.",
    )
    val phraseRepeat = t("Повтори фразу", "Repeat the passphrase")
    val phraseCurrent = t("Введи поточну фразу", "Enter your current passphrase")
    val phraseDuress = t("Фраза для стирання", "Duress passphrase")
    val phraseDuressText = t(
        "Введи її на старті замість звичайної, і все зітреться. Від 12 символів.",
        "Enter it at start instead of the usual one and everything is erased. 12 characters or more.",
    )
    val phraseDuressRepeat = t("Повтори фразу для стирання", "Repeat the duress passphrase")
    val phraseSixHint = t(
        "Запиши ці слова, доки не запам’ятаєш. Відновити фразу неможливо.",
        "Write these words down until you know them. The passphrase cannot be recovered.",
    )
    val opening = t("Відкриваю…", "Opening…")
    val openQuietly = t("Відкрити Quietly", "Open Quietly")
    val suggestSix = t("Запропонувати шість слів", "Suggest six words")
    val phraseWrong = t("Неправильна фраза", "Wrong passphrase")
    fun phraseShort(c: Int) = t(
        "Замало: $c з 12 символів. Кілька слів запам’ятати легше, ніж набір знаків.",
        "Too short: $c of 12 characters. A few words are easier to remember than random signs.",
    )
    val phraseIsUsual = t("Це твоя звичайна фраза. Потрібна інша.", "This is your usual passphrase. Choose another.")
    val phraseIsDuress = t("Це твоя фраза для стирання. Потрібна інша.", "This is your duress passphrase. Choose another.")
    val phraseNoMatch = t("Фрази не збігаються, спробуй ще раз", "The passphrases do not match, try again")
    val phraseChanged = t("Фразу змінено", "Passphrase changed")

    // ---- recovery code ----
    val checkNote = t("Перевірмо запис", "Let’s check your note")
    val checkNoteText = t("Введи з папірця третю й сьому групи.", "Enter the third and the seventh group from your paper.")
    fun group(i: Int) = t("Група $i", "Group $i")
    val showCodeAgain = t("Показати код ще раз", "Show the code again")
    val bothGroupsWrong = t("Обидві групи не збігаються. Можливо, записано інший код.", "Neither group matches. Maybe this is a different code.")
    fun groupWrong(i: Int) = t("Група $i не збігається. Виправ її на папірці.", "Group $i does not match. Correct it on your paper.")
    val codeChecked = t("Код перевірено", "Code checked")
    val newRecoveryCode = t("Новий код відновлення", "Your new recovery code")
    val newRecoveryCodeText = t(
        "Старий код уже не діє. Запиши цей і викинь старий папірець.",
        "The old code no longer works. Write this one down and throw the old paper away.",
    )
    val recoveryCodeText = t(
        "Запиши його на папір. Загубиш телефон, забудеш PIN чи зітреш Quietly, і код поверне тобі нік. Повідомлення він не поверне.",
        "Write it down on paper. If you lose the phone, forget the PIN or erase Quietly, the code brings your username back. It does not bring messages back.",
    )
    val noOil = t("Літер O, I та L у коді немає, це нуль і одиниця.", "There are no letters O, I or L in it, only zero and one.")
    val writeNext = t(
        "Запиши поруч нік і сервер, бо сам код акаунта не знайде:",
        "Write your username and server next to it, because the code alone cannot find the account:",
    )
    val writeNextDate = t(
        "Запиши поруч нік, сервер і дату, бо сам код акаунта не знайде:",
        "Write your username, server and the date next to it, because the code alone cannot find the account:",
    )
    val codeIsAccount = t(
        "З цим кодом будь-хто забере твій акаунт. Не фотографуй його й нікому не надсилай.",
        "Anyone with this code can take your account. Do not photograph it or send it to anyone.",
    )
    val codeWritten = t("Код записано", "I wrote it down")
    val later = t("Пізніше", "Later")
    val recoverText = t(
        "Поверне нік на новому телефоні. Повідомлення не поверне.",
        "Brings your username back on a new phone. It does not bring messages back.",
    )
    val replaceCode = t("Замінити код", "Replace the code")
    val replaceCodeHint = t("Якщо його хтось бачив або телефон був у чужих руках", "If someone saw it or had your phone")
    val replaceAsk = t("Замінити код і ключі?", "Replace the code and keys?")
    val replaceText = t(
        "Старий код перестане діяти. Комп’ютери доведеться прив’язати знову, а друзі побачать, що твій код безпеки змінився. Чати на цьому телефоні лишаться.",
        "The old code stops working. Computers have to be linked again, and friends see that your safety number changed. Chats on this phone stay.",
    )
    val replace = t("Замінити", "Replace")

    // ---- getting back in ----
    val haveAccount = t("Уже маю акаунт", "I have an account")
    val haveAccountText = t(
        "Старі чати сюди не перенесуться: вони лише на пристрої, де були.",
        "Old chats will not move here. They stay on the device they were on.",
    )
    val linkToPhone = t("Прив’язати до телефона", "Link to your phone")
    val linkToOther = t("Прив’язати до іншого пристрою", "Link to another device")
    val linkToPhoneHint = t("Телефон з акаунтом у тебе під рукою", "The phone with your account is at hand")
    val enterCode = t("Ввести код відновлення", "Enter the recovery code")
    val enterCodeHint = t("Телефон загублено, зламано або Quietly на ньому стерто", "The phone is lost or broken, or Quietly was erased on it")
    val makeMain = t("Зробити основним", "Make this the main device")
    val restoreAccount = t("Відновити акаунт", "Restore your account")
    val makeMainText = t(
        "Якщо телефон загублено, цей комп’ютер може стати основним: прив’язувати нові пристрої й відв’язувати старі. Чати на ньому лишаться.",
        "If the phone is lost, this computer can become the main device: link new devices and remove old ones. Its chats stay.",
    )
    val server = t("Сервер", "Server")
    val username = t("Нік", "Username")
    fun ofChars(c: Int, all: Int) = t("$c з $all символів", "$c of $all characters")
    val codeHint = t("34 символи з папірця. Великі літери й пропуски ставити не треба.", "34 characters from your paper. No need for capitals or spaces.")
    val codeTypo = t(
        "У коді помилка. Звір його з папірцем: легко сплутати 8 і B, 5 і S, H і N.",
        "There is a mistake in the code. Compare it with your paper: 8 and B, 5 and S, H and N are easy to mix up.",
    )
    val codeComplete = t("Код записано правильно", "The code is complete")
    val codeReplaced = t("Цей код уже замінено новим. Пошукай новіший запис.", "This code was replaced by a newer one. Look for a more recent note.")
    val codeNotThisAccount = t("Цей код не від цього акаунта. Перевір, чи це той папірець.", "This code is not for this account. Check that it is the right paper.")
    fun codeNotThisUser(user: String) = t(
        "Цей код не від ніка @$user, або сервер повернувся до старого стану. Перевір нік. Старіший код не пробуй, краще відкрий Quietly на своєму іншому пристрої.",
        "This code is not for @$user, or the server went back to an old state. Check the username. Do not try an older code. Use another device of yours if you have one.",
    )
    fun restoreNoUser(user: String) = t(
        "Ніка @$user немає на цьому сервері. Перевір нік і сервер.",
        "There is no @$user on this server. Check the username and the server.",
    )
    val keepTitle = t("Які пристрої лишити?", "Which devices stay?")
    val keepText = t(
        "Познач лише ті, що досі твої й у тебе. Решту буде відв’язано, їх можна прив’язати знову.",
        "Tick only the ones that are still yours and with you. The rest are removed and can be linked again.",
    )
    fun deviceNo(i: Int) = t("Пристрій №$i", "Device №$i")
    fun linkedOn(at: Moment) = t("Прив’язано ${date(at)}", "Linked on ${date(at)}")
    fun oldPhone(i: Int) = t("Старий телефон, №$i", "The old phone, №$i")
    val replacedByComputer = t("Його замінить цей комп’ютер", "This computer takes its place")
    val replacedByThis = t("Його замінить цей пристрій", "This device takes its place")
    val numberOnDevice = t("Номер пристрою видно на ньому самому: Налаштування, Пристрої.", "Each device shows its own number: Settings, Devices.")
    fun keepCount(c: Int) = if (c == 0) {
        t("Не лишати жодного", "Keep none")
    } else {
        t("Лишити $c ${n(c, "пристрій", "пристрої", "пристроїв", "", "")}", "Keep $c ${if (c == 1) "device" else "devices"}")
    }
    val lostTitle = t("Чи міг хтось відкрити старий телефон?", "Could someone have opened the old phone?")
    val lostNo = t("Ні, він був заблокований", "No, it was locked")
    val lostNoText = t(
        "Загублено, зламано, стерто або лежить у тебе. Друзі побачать лише рядок про новий пристрій.",
        "Lost, broken, erased or still with you. Friends only see a line about a new device.",
    )
    val newerCodeTitle = t("Чи є в тебе новіший код?", "Do you have a newer code?")
    val newerCodeHere = t("Код на цьому пристрої від", "The code on this device is from")
    val newerCodeText = t(
        "Глянь на дату біля коду на папері. Якщо замінити вже замінений код, друзі більше не приймуть твій акаунт.",
        "Look at the date next to the code on paper. If a code is replaced a second time, friends will never accept your account again.",
    )
    val newerCodeTyped = t(
        "Глянь на дати біля кодів на папері. Якщо замінити вже замінений код, друзі більше не приймуть твій акаунт.",
        "Look at the dates next to the codes on paper. If a code is replaced a second time, friends will never accept your account again.",
    )
    val newerCodeNo = t("Ні, це останній", "No, this is the latest")
    val newerCodeNoText = t("Створимо нові ключі й новий код.", "We make new keys and a new code.")
    val newerCodeYes = t("Так, є новіший", "Yes, there is a newer one")
    val newerCodeYesText = t("Тоді нові ключі не потрібні.", "Then no new keys are needed.")
    val newerCodeStop = t(
        "Код не замінено. Відкрий Quietly на пристрої, який показав новіший код.",
        "The code was not replaced. Open Quietly on the device that showed you the newer code.",
    )
    val newerCodeType = t("Введи новіший код", "Enter the newer code")
    val clockWrong = t(
        "Годинник цього пристрою відстає або поспішає. Вистав точний час і спробуй ще раз.",
        "The clock of this device is slow or fast. Set the right time and try again.",
    )
    val lostYes = t("Міг, або я не знаю", "Yes, or I am not sure")
    val lostYesText = t(
        "Або хтось бачив код. Створимо нові ключі й новий код, інші пристрої доведеться прив’язати знову, а друзі побачать новий код безпеки.",
        "Or someone saw the code. We make new keys and a new code, other devices have to be linked again, and friends see a new safety number.",
    )
    val nowMain = t("Цей комп’ютер тепер основний", "This computer is now the main device")

    // ---- devices ----
    val phone = t("Телефон", "Phone")
    val thisPhone = t("Цей телефон", "This phone")
    val thisComputer = t("Цей комп’ютер", "This computer")
    fun mainDevice(i: Int, at: Moment) = t("Основний, №$i. Акаунт створено ${date(at)}", "Main device, №$i. Account created on ${date(at)}")
    fun linkedDevice(i: Int, at: Moment, now: Moment): String = if (at.epochDay == now.epochDay) {
        t("№$i. Прив’язано сьогодні о ${time(at)}", "№$i. Linked today at ${time(at)}")
    } else {
        t("№$i. Прив’язано ${date(at)}", "№$i. Linked on ${date(at)}")
    }
    val onlyPhoneLinks = t(
        "Прив’язувати й відв’язувати пристрої можна лише з телефона, бо він основний.",
        "Only the phone can link and remove devices, because it is the main one.",
    )
    val phoneLost = t("Телефон загублено?", "Lost the phone?")
    val phoneLostHint = t("Зроби основним цей комп’ютер за кодом відновлення", "Make this computer the main device with the recovery code")
    val devicesText = t(
        "Разом до 5 пристроїв. Новий бачить лише те, що надійшло після прив’язки: старі чати на нього не переносяться.",
        "Up to 5 devices in all. A new one sees only what arrives after linking: old chats are not copied to it.",
    )
    val linkDevice = t("Прив’язати пристрій", "Link a device")
    val sameDigitsComputer = t("Чи ті самі цифри на комп’ютері?", "Does the computer show the same digits?")
    fun computerCalls(name: String) = t(
        "Комп’ютер назвався «$name». Він читатиме всі нові повідомлення й писатиме від твого імені, доки не відв’яжеш.",
        "The computer calls itself “$name”. It will read every new message and write in your name until you remove it.",
    )
    val linkOnlyInFront = t(
        "Прив’язуй, лише якщо він перед тобою. Якщо сканувати попросив хтось інший, це обман.",
        "Link it only if it is in front of you. If someone else asked you to scan, it is a trick.",
    )
    val sameLink = t("Ті самі, прив’язати", "The same, link it")
    val digitsDiffer = t("Цифри інші", "They differ")
    val nothingLinked = t("Нічого не прив’язано", "Nothing was linked")
    val nothingLinkedText = t(
        "Якщо цифри різні, код міг підставити хтось сторонній. Відкрий на комп’ютері новий код і спробуй ще раз.",
        "Different digits can mean that somebody swapped the code. Open a new code on the computer and try again.",
    )
    val scanNewCode = t("Сканувати новий код", "Scan a new code")
    val linkScanText = t(
        "На комп’ютері відкрий Quietly, вибери «Уже маю акаунт», потім «Прив’язати до телефона» і наведи камеру на код.",
        "Open Quietly on the computer, choose “I have an account”, then “Link to your phone”, and point the camera at the code.",
    )
    val linkPasteText = t(
        "На новому пристрої вибери «Уже маю акаунт», потім «Прив’язати», скопіюй код і встав його сюди.",
        "On the new device choose “I have an account”, then “Link”, copy the code and paste it here.",
    )
    val linkCode = t("Код нового пристрою", "Code of the new device")
    val copyCode = t("Скопіювати код", "Copy the code")
    val linkServer = t("Твій сервер", "Your server")
    val linkServerText = t("Сервер, на якому твій акаунт. Телефон показує адресу поруч із кодом відновлення.", "The server with your account. Your phone shows the address next to the recovery code.")
    val changeServer = t("Інший сервер", "Another server")
    val linkExpired = t("Час цього коду минув. Відкрий новий.", "This code has expired. Open a new one.")
    val linkUsed = t("Цим кодом міг скористатися хтось інший. Нічого не прив’язано, відкрий новий код.", "Somebody else may have used this code. Nothing was linked, open a new code.")
    val linkOtherServer = t("Цей код для іншого сервера.", "This code is for another server.")
    val tooManyDevices = t("Більше пʼяти пристроїв не можна. Спершу відв’яжи зайвий.", "Five devices are the limit. Remove one first.")
    val computerLinked = t("Комп’ютер прив’язано", "Computer linked")
    fun removeDeviceAsk(name: String) = t("Відв’язати «$name»?", "Remove “$name”?")
    val removeDeviceText = t(
        "Він більше не отримуватиме повідомлень. Те, що вже на ньому, лишиться там.",
        "It will stop receiving messages. What is already on it stays there.",
    )
    val removeDevice = t("Відв’язати", "Remove")
    val computerRemoved = t("Комп’ютер відв’язано", "Computer removed")
    val sameDigitsPhone = t("Чи ті самі цифри на телефоні?", "Does the phone show the same digits?")
    val opensAccount = t("Тут відкриється акаунт", "This will open the account")
    val confirmOnBoth = t("Підтверди на обох пристроях.", "Confirm on both devices.")
    val theSame = t("Ті самі", "The same")
    val scanWithPhone = t("Відскануй з телефона", "Scan this with your phone")
    val scanWithPhoneText = t(
        "У Quietly на телефоні: Налаштування, Пристрої, Прив’язати пристрій. Код діє 5 хвилин.",
        "In Quietly on the phone: Settings, Devices, Link a device. The code is valid for 5 minutes.",
    )
    val nothingLinkedNewCode = t("Нічого не прив’язано. Ось новий код.", "Nothing was linked. Here is a new code.")

    // ---- first run ----
    val welcomeTitle = t("Листування, яке читаєте тільки ви двоє", "Messages that only the two of you can read")
    val welcomeText = t("Потрібен лише нік. Телефон, пошта й контакти не потрібні.", "All you need is a username. No phone number, email or contacts.")
    val createAccount = t("Створити акаунт", "Create an account")
    val haveInvite = t("Маю запрошення", "I have an invite")
    val newAccount = t("Новий акаунт", "New account")
    fun invitedTo(server: String) = t("Тебе запросили на $server", "You are invited to $server")
    val invitedText = t("Сервер і код уже вписано. Запрошення одноразове.", "The server and the code are filled in. The invite works once.")
    val inviteCode = t("Код запрошення", "Invite code")
    val usernameRules = t("3–32 символи: латинські літери, цифри, _", "3 to 32 characters: a–z, 0–9 and _")
    val usernameTaken = t("Цей нік уже зайнятий", "This username is taken")
    val keysStay = t(
        "Ключі акаунта будуть лише на цьому пристрої. Далі отримаєш код відновлення, який треба записати на папір.",
        "The account keys stay on this device only. Next you get a recovery code to write down on paper.",
    )
    val askingServer = t("Питаю сервер…", "Asking the server…")
    val serverNeedsInvite = t("Сервер приймає нових людей за запрошенням", "This server takes new people by invitation")
    val serverSilent = t("Сервер не відповідає. Перевір адресу.", "The server does not answer. Check the address.")
    val serverVersion = t("Сервер працює на іншій версії Quietly.", "The server runs another version of Quietly.")
    val addressNotSecure = t("Потрібна адреса, що починається з https://", "The address has to start with https://")
    val registrationOff = t("Реєстрацію вимкнено", "Registration is turned off")
    fun registrationOffText(server: String) = t(
        "Власник $server зараз не приймає нових людей. Наявні акаунти працюють, їх можна прив’язати або відновити.",
        "The owner of $server is not taking new people now. Existing accounts work and can be linked or restored.",
    )
    val inviteHint = t("Його дає власник сервера. У посиланні або QR він уже є.", "The server’s owner gives it out. A link or QR already contains it.")
    val inviteTypo = t("У коді помилка. Перевір літери й цифри.", "There is a mistake in the code. Check the letters and digits.")
    val inviteRejected = t(
        "Сервер не прийняв цей код: термін минув, його вже використали або скасували. Попроси новий.",
        "The server did not accept this code: it expired, was already used or was withdrawn. Ask for a new one.",
    )
    val makingKeys = t("Створюю ключі", "Creating your keys")
    val makingKeysText = t(
        "Пристрій розв’язує коротку задачу замість капчі. Це кілька секунд.",
        "The device solves a short puzzle instead of a captcha. It takes a few seconds.",
    )
    val checkingCode = t("Звіряю код", "Checking the code")
    val checkingCodeText = t("Код лишається на цьому пристрої, сервер його не бачить.", "The code stays on this device, the server does not see it.")
    val restoring = t("Відновлюю акаунт", "Restoring your account")
    val restoringText = t("Сервер додає цей пристрій замість старого.", "The server puts this device in place of the old one.")
    val newKeys = t("Створюю нові ключі", "Creating new keys")
    val newKeysText = t("Старі ключі й код перестають діяти.", "The old keys and the old code stop working.")
    val waitingForPhone = t("Чекаю на телефон", "Waiting for the phone")
    val waitingForPhoneText = t("Підтверди там, що цифри ті самі.", "Confirm there that the digits are the same.")

    // ---- when something goes wrong ----
    val damagedTitle = t("Не вдається прочитати ключі", "The keys cannot be read")
    val damagedText = t(
        "Файл, що захищає твої дані, зник або пошкоджений. Quietly нічого не видаляє без твого дозволу. Якщо маєш код відновлення, можна почати заново й повернути нік, але не повідомлення.",
        "The file that guards your data is missing or damaged. Quietly deletes nothing without asking. With the recovery code you can start again and get your username back, but not the messages.",
    )
    val eraseAll = t("Стерти й почати заново", "Erase and start again")
    val eraseAllAsk = t("Стерти все на цьому пристрої?", "Erase everything on this device?")
    val eraseAllText = t("Повідомлення, фото й ключі зникнуть назавжди.", "Messages, photos and keys will be gone for good.")
    val troubleKeys = t(
        "Хтось замінив ключі твого акаунта. Quietly нічого не надсилає. Якщо це не ти, віднови акаунт за кодом.",
        "Somebody replaced the keys of your account. Quietly sends nothing. If it was not you, restore the account with your code.",
    )
    val troubleNeedsCode = t(
        "Сервер повернувся до старого стану й не приймає твій акаунт. Повідомлення не надходять. Віднови акаунт за кодом.",
        "The server went back to an old state and does not accept your account. No messages arrive. Restore the account with your code.",
    )
    val troubleRemoved = t(
        "Цей пристрій від’єднано від акаунта. Старі повідомлення лишаються тут, нові не надходять.",
        "This device was removed from the account. Old messages stay here, new ones do not arrive.",
    )
    val troubleClock = t(
        "Годинник цього пристрою помиляється більш ніж на добу. Перевір дату й час у налаштуваннях.",
        "The clock of this device is wrong by more than a day. Check the date and time in its settings.",
    )
    val troubleNotAccepted = t(
        "Друзі не пишуть на твій новий основний пристрій: після відновлення лишився такий, який уже колись відв’язували. Відв’яжи на основному ті, що лишились.",
        "Friends do not write to your new main device: one that had been removed before was kept when you restored. Remove the kept ones on the main device.",
    )
    val troubleGap = t(
        "Поки тебе не було, скринька переповнилася, і частина повідомлень не дійшла. Попроси надіслати їх ще раз.",
        "Your mailbox was full while you were away, and some messages did not arrive. Ask people to send them again.",
    )
    val unconfirmed = t("Відправника не підтверджено", "Sender not confirmed")
    val fileRefused = t("Не вдалося додати файл. Можливо, він порожній або більший за 100 МБ.", "The file could not be added. It may be empty or larger than 100 MB.")
    val runsCode = t("Цей файл може запустити програму", "This file can run a program")
    val runsCodeText = t("Відкривай, лише якщо чекаєш на нього й довіряєш тому, хто надіслав.", "Open it only if you expect it and trust the person who sent it.")
    val failedNetwork = t("Сервер не відповідає. Спробуй ще раз трохи згодом.", "The server does not answer. Try again a little later.")
    val failedLimit = t("Забагато спроб. Зачекай кілька хвилин.", "Too many tries. Wait a few minutes.")
    val failed = t("Не вийшло. Спробуй ще раз.", "That did not work. Try again.")
}
