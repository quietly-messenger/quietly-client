package org.quietly.phonecheck

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.hardware.biometrics.BiometricManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

/** One button and one list. The phone is locked once and restarted once, and the last screen is the result. */
class CheckActivity : Activity() {
    private lateinit var out: Results
    private lateinit var title: TextView
    private lateinit var hint: TextView
    private lateinit var button: Button
    private lateinit var report: TextView
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        out = Results(this)
        if (out.stage == Results.Stage.RUNNING) out.stage = Results.Stage.IDLE // killed half-way: start over
        val pad = (16 * resources.displayMetrics.density).toInt()
        title = TextView(this).apply { textSize = 20f }
        hint = TextView(this).apply { textSize = 15f; setPadding(0, pad / 2, 0, pad / 2) }
        button = Button(this)
        report = TextView(this).apply { textSize = 13f; setPadding(0, pad / 2, 0, 0); setTextIsSelectable(true) }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            for (v in listOf(title, hint, button, report)) addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        setContentView(ScrollView(this).apply { addView(column); fitsSystemWindows = true })
    }

    override fun onResume() {
        super.onResume()
        when (out.stage) {
            Results.Stage.LOCK_PHONE -> if (LockTimer.finished(out)) {
                LockTimer.report(out)
                val gap = out.long("frozen.gap") / 1000
                out.put("42frozen", Mark.INFO, "Застосунок у фоні стояв без руху до $gap с")
                out.stage = Results.Stage.RESTART_PHONE
            }
            // The boot message can be late or blocked by the phone's own battery manager, so the uptime decides too.
            Results.Stage.RESTART_PHONE -> if (SystemClock.elapsedRealtime() < out.long("restart.from")) out.stage = Results.Stage.AFTER_RESTART
            else -> {}
        }
        if (out.stage == Results.Stage.RESTART_PHONE && out.long("restart.from") == 0L) out.setLong("restart.from", SystemClock.elapsedRealtime())
        tick()
    }

    override fun onPause() {
        ui.removeCallbacksAndMessages(null)
        super.onPause()
    }

    private fun tick() {
        if (out.stage == Results.Stage.AFTER_RESTART && SystemClock.elapsedRealtime() > SERVICE_WATCH_MS) finishAfterRestart()
        draw()
        ui.postDelayed(::tick, 1_000)
    }

    private fun draw() {
        val stage = out.stage
        title.text = when (stage) {
            Results.Stage.IDLE -> "Перевірка телефона для Quietly"
            Results.Stage.RUNNING -> "Перевіряю…"
            Results.Stage.LOCK_PHONE -> "Крок 2 з 3: заблокуй телефон"
            Results.Stage.RESTART_PHONE -> "Крок 3 з 3: перезапусти телефон"
            Results.Stage.AFTER_RESTART -> "Ще трохи"
            Results.Stage.DONE -> verdict()
        }
        hint.text = when (stage) {
            Results.Stage.IDLE -> "Застосунок не має доступу до інтернету й до твоїх даних. Натисни кнопку, далі він сам підкаже, що робити."
            Results.Stage.RUNNING -> "Це до хвилини. Не закривай застосунок."
            Results.Stage.LOCK_PHONE -> "Погаси екран і не чіпай телефон 11 хвилин. Краще без зарядки. Потім відкрий цей застосунок знову."
            Results.Stage.RESTART_PHONE -> "Після ввімкнення розблокуй телефон, зачекай 3 хвилини й відкрий цей застосунок."
            Results.Stage.AFTER_RESTART -> "Зачекай на цьому екрані до 4 хвилин від увімкнення телефона."
            Results.Stage.DONE -> "Зроби скріншот цього екрана й надішли мені. Після цього застосунок можна видалити."
        }
        button.visibility = if (stage == Results.Stage.IDLE || stage == Results.Stage.DONE) Button.VISIBLE else Button.GONE
        button.text = if (stage == Results.Stage.DONE) "Скопіювати текстом" else "Почати"
        button.setOnClickListener { if (out.stage == Results.Stage.DONE) copy() else begin() }
        val text = out.lines().joinToString("\n") { "${it.mark.sign} ${it.text}" }
        if (report.text.toString() != text) report.text = text
    }

    private fun verdict(): String {
        val lines = out.lines().associateBy { it.key }
        fun ok(k: String) = lines[k]?.mark == Mark.OK
        return when {
            ok("22strongbox1") && ok("22strongbox2") && ok("22strongbox3") -> "Готово: спроби PIN рахує залізо (StrongBox)"
            ok("21tee1") && ok("21tee2") && ok("21tee3") -> "Готово: спроби PIN рахує залізо (TEE)"
            else -> "Готово: апаратного ліку спроб немає"
        }
    }

    private fun begin() {
        out.clear()
        out.stage = Results.Stage.RUNNING
        draw()
        thread {
            device()
            KeystoreChecks(applicationContext, out).run()
            LibraryChecks(applicationContext, out).run()
            LockTimer.start(applicationContext, out)
            frozen = Ticker(out, "frozen")
            out.stage = Results.Stage.LOCK_PHONE
        }
    }

    private fun device() {
        out.put("10device", Mark.INFO, "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), латка ${Build.VERSION.SECURITY_PATCH}")
        val bio = if (Build.VERSION.SDK_INT >= 30) {
            getSystemService(BiometricManager::class.java).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        } else {
            false
        }
        out.put("11system", Mark.INFO, "${Build.SUPPORTED_ABIS.first()}, сторінка ${Os.sysconf(OsConstants._SC_PAGESIZE) / 1024} КіБ, надійна біометрія ${if (bio) "є" else "не налаштована"}")
    }

    private fun finishAfterRestart() {
        KeystoreChecks(this, out).afterRestart()
        KeepAliveService.report(this, out)
        out.stage = Results.Stage.DONE
    }

    private fun copy() = getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Quietly", "${title.text}\n${report.text}"))

    companion object {
        private const val SERVICE_WATCH_MS = 4 * 60_000L
        private var frozen: Ticker? = null
    }
}
