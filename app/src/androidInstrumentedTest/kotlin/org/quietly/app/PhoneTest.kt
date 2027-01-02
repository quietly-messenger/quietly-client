package org.quietly.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.quietly.app.core.Answer
import org.quietly.app.core.Conversation
import org.quietly.app.core.MessageItem
import org.quietly.app.core.MessageStatus
import org.quietly.app.core.PhotoState
import org.quietly.app.core.Pick
import org.quietly.app.core.PinKind
import org.quietly.app.core.Stage
import org.quietly.app.ui.AppUi
import org.quietly.client.api.Server
import org.quietly.client.api.ServerUrl
import org.quietly.client.crypto.JnaLibrary
import org.quietly.client.lock.BiometricKeys
import org.quietly.client.lock.PhoneKeys
import org.quietly.client.lock.Stretch
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.regex.Pattern

/**
 * One person uses this app with the fingers, and a friend without a screen answers. Needs a development server that
 * the phone reaches: QUIETLY_PHONE_SERVER=http://localhost:8080.
 */
@RunWith(AndroidJUnit4::class)
class PhoneTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server: String? = InstrumentationRegistry.getArguments().getString("server")
    private val phone = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val core get() = context.quietly.core
    private val s get() = if (speaksUkrainian()) AppUi.ukrainian else AppUi.english
    private var friend: Friend? = null

    /** Another installation of the same app, as far as its files and keys go. */
    private inner class Friend(val name: String) {
        private val files = File(context.cacheDir, "friend")
        private val device = object : Device by context.quietly.device {
            override val folder = files.toPath().resolve("data")
            override val phone = false
            override val phoneKeys: PhoneKeys? = null
            override val biometricKeys: BiometricKeys? = null
            override fun seal(data: ByteArray) = data
            override fun unseal(data: ByteArray) = data
            override fun notifyNewMessage() = Unit
            override fun clearNotifications() = Unit
            override fun connectionChanged() = Unit
            override fun deleteOpenedFiles() = Unit
            override fun erased() = Unit
            override fun hasPush() = false
            override fun startPush(key: String?) = Unit
            override fun stopPush() = Unit
            override fun failed(e: Exception) {
                e.printStackTrace()
            }
        }
        val core = Stretch(16 * 1024, 1, 1).let { weak -> RealCore(device, JnaLibrary.load(), weak, weak) }

        init {
            files.deleteRecursively()
            files.mkdirs()
            core.start()
            waitFor("the friend's start") { core.stage.value == Stage.Welcome }
            runBlocking {
                assertEquals(Answer.Ok(Unit), core.entry.register(server!!, name, null))
                assertTrue(core.lock.setPassphrase("one two three four"))
                assertTrue(core.lock.setPin("482913", PinKind.TEXT))
                core.entry.finish()
            }
        }
    }

    @After
    fun erase() = runBlocking {
        friend?.core?.eraseDevice()
        if (core.stage.value is Stage.Open) core.eraseDevice()
    }

    private fun <T : Any> waitFor(what: String, seconds: Int = 90, f: () -> T?): T = runBlocking {
        val end = SystemClock.elapsedRealtime() + seconds * 1000
        while (SystemClock.elapsedRealtime() < end) {
            val found = try {
                f()
            } catch (_: StaleObjectException) {
                null // drawn again in the meantime
            }
            found?.takeIf { it != false }?.let { return@runBlocking it }
            delay(50)
        }
        throw AssertionError("waited in vain for $what; on the screen: " + phone.findObjects(By.pkg(context.packageName)).mapNotNull { it.text ?: it.contentDescription }.filter { it.isNotBlank() })
    }

    private fun see(what: BySelector): UiObject2 = waitFor("$what") { phone.wait(Until.findObject(what), 500) ?: answerAndroid() }

    /** Android's own questions after the first chat: notifications, and the battery. */
    private fun answerAndroid(): UiObject2? {
        val allow = phone.findObject(By.res(Pattern.compile(".*:id/permission_allow_button")))
        when {
            allow != null -> allow.click()
            phone.currentPackageName == "com.android.settings" -> phone.pressBack()
            phone.hasObject(text(s.batteryTitle)) -> phone.findObject(text(s.later))?.click()
        }
        return null
    }
    private fun text(t: String) = By.text(t)
    private fun label(t: String) = By.desc(t)
    private fun tap(what: BySelector) {
        // What was found can be drawn again before it is pressed; then it is looked for once more.
        waitFor("a tap on $what") {
            see(what).click()
            true
        }
        phone.waitForIdle()
    }

    private fun type(field: BySelector, text: String) {
        // Compose gives the name of a field to a node of its own inside the field. And a new field does not always take a text.
        waitFor("\"$text\" in $field") {
            see(field).let { if (it.className == EDIT_TEXT) it else it.parent }?.text = text
            phone.wait(Until.hasObject(By.text(text)), 3000)
        }
    }

    private fun pin(digits: String, ok: String) {
        for (d in digits) tap(text("$d"))
        tap(label(ok))
    }

    /** What the person sees. The system itself gets no picture of this app, which is why the window draws one. */
    private fun shot(name: String) {
        SystemClock.sleep(700)
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File) ?: context.getExternalFilesDir(null)!!
        folder.mkdirs()
        val activity = context.quietly.device.activity ?: return
        lateinit var b: Bitmap
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val v = activity.window.decorView
            b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
        }
        File(folder, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun Conversation.find(what: String, f: (MessageItem) -> Boolean): MessageItem = waitFor(what) { messages.value.items.lastOrNull(f) }

    private fun photo(name: String, from: Int, to: Int) = ByteArrayOutputStream().also { out ->
        val b = Bitmap.createBitmap(2400, 1800, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, 1800f, from, to, Shader.TileMode.CLAMP) })
        c.drawCircle(1700f, 500f, 220f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 236, 170) })
        b.compress(Bitmap.CompressFormat.JPEG, 90, out)
    }.toByteArray().let { bytes -> Pick(name, true) { take -> take(bytes); true } }

    @Test(timeout = 900_000)
    fun registerWriteLockAndSearch() = runBlocking<Unit> {
        assumeTrue("QUIETLY_PHONE_SERVER is not set", server != null)
        waitFor("the start") { core.stage.value != Stage.Starting }
        // First of all without the app's own words for errors.
        val url = ServerUrl.parse(server!!, context.quietly.device.addressRule)
        Server(url, context.quietly.device.httpEngine(url), System::currentTimeMillis).use { it.info() }
        val n = java.lang.Long.toString(System.currentTimeMillis(), 36)
        val me = "olena_$n"
        val f = Friend("denys_$n").also { friend = it }

        // A new account with a PIN.
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        see(text(s.createAccount))
        shot("01-welcome")
        tap(text(s.createAccount))
        type(label(s.server), server!!)
        type(label(s.username), me)
        shot("02-account")
        waitFor("the button") { phone.findObject(text(s.next))?.takeIf { it.isEnabled || it.parent?.isEnabled == true } }
        phone.pressBack() // closes the keyboard, if there is one
        if (phone.findObject(text(s.next)) == null) tap(text(s.createAccount)) else tap(text(s.next))
        see(text(s.pinCreate))
        shot("03-pin")
        pin("111111", s.next)
        see(text(s.pinWeak))
        repeat(6) { phone.findObject(label(s.deleteDigit))?.click() }
        pin(PIN, s.next)
        see(text(s.pinRepeat))
        pin(PIN, s.next)
        see(text(s.codeWritten))
        shot("04-code")
        tap(text(s.later))
        see(text(s.emptyTitle))
        shot("05-empty")

        // The first chat.
        tap(text(s.addContact))
        type(label(s.friendUsername), f.name)
        tap(text(s.write))
        type(label(s.messageHint), "Привіт! Їдемо в Карпати?")
        tap(label(s.send))
        val request = waitFor("the request") { f.core.chats.value?.firstOrNull { it.request } }
        assertEquals(me, request.name)
        f.core.acceptRequest(request.id)
        val theirs = f.core.conversation(request.id)
        theirs.find("the first message") { it.text == "Привіт! Їдемо в Карпати?" }
        theirs.send("Так! Ось фото з минулого разу", null)
        see(By.textContains("Ось фото"))

        // Photos in both directions.
        theirs.sendPrepared(listOf(f.core.prepare(photo("IMG_1.jpg", Color.rgb(64, 96, 160), Color.rgb(240, 180, 120)))!!), "", null)
        see(label("${s.openPhoto} 1"))
        tap(label(s.back))
        see(text(f.name))

        // The system's picker is not the app's, so this photo is handed over where the picker would do it.
        val mine = core.conversation(core.chats.value!!.single().id)
        mine.find("the photo") { m -> m.photos.singleOrNull()?.state == PhotoState.READY }
        mine.sendPrepared(listOf(core.prepare(photo("IMG_2.jpg", Color.rgb(30, 60, 70), Color.rgb(160, 200, 170)))!!), "А це моє", null)
        theirs.find("my photo") { m -> m.photos.singleOrNull()?.state == PhotoState.READY && m.text == "А це моє" }
        mine.find("the delivery") { it.text == "А це моє" && it.status == MessageStatus.DELIVERED }
        shot("06-list")
        tap(text(f.name))
        see(By.textContains("А це моє"))
        theirs.send("Гарно!", null)
        see(By.textContains("Гарно!"))
        SystemClock.sleep(1500) // the list glides to it
        shot("07-chat")
        tap(label(s.back))

        // While it is locked, nobody reads anything, and a notification comes without a name or a text.
        tap(label(s.lockNow))
        see(text(s.pinEnter))
        shot("08-lock")
        phone.pressHome()
        SystemClock.sleep(3000)
        val notifications = context.getSystemService(NotificationManager::class.java)
        assertFalse(notifications.activeNotifications.any { it.id == 1 })
        theirs.send("Ти де?", null)
        val note = waitFor("the notification") { notifications.activeNotifications.firstOrNull { it.id == 1 } }.notification
        assertEquals(s.newMessage, note.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
        assertEquals(null, note.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
        assertTrue(core.stage.value == Stage.Locked)

        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        pin("482914", s.unlock)
        see(text(s.wrongPin))
        pin(PIN, s.unlock)
        see(By.textContains("Ти де?"))
        waitFor("no notification") { notifications.activeNotifications.none { it.id == 1 } }

        // Search finds words by their beginning, in any case.
        tap(text(s.search))
        type(label(s.searchHint), "карпат")
        see(By.textContains("Карпати"))
        shot("09-search")
        assertNotNull(phone.findObject(By.textContains(f.name)) ?: phone.findObject(By.descContains(f.name)))
    }

    private companion object {
        const val PIN = "482913"
        const val EDIT_TEXT = "android.widget.EditText"
    }
}
