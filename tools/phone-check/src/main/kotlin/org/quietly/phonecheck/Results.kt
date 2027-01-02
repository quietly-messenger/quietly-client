package org.quietly.phonecheck

import android.content.Context
import android.content.SharedPreferences

enum class Mark(val sign: String) { OK("✓"), BAD("✗"), INFO("•") }

/** One line of the report. Lines are kept in order of their key, so every run reads the same. */
data class Line(val key: String, val mark: Mark, val text: String)

/** Everything survives a restart of the phone: that restart is part of the test. */
class Results(context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences("check", Context.MODE_PRIVATE)

    enum class Stage { IDLE, RUNNING, LOCK_PHONE, RESTART_PHONE, AFTER_RESTART, DONE }

    var stage: Stage
        get() = Stage.valueOf(prefs.getString("stage", Stage.IDLE.name)!!)
        set(v) = prefs.edit().putString("stage", v.name).commit().let { }

    @Synchronized
    fun put(key: String, mark: Mark, text: String) {
        prefs.edit().putString("line.$key", mark.name + "|" + text).commit()
    }

    fun lines(): List<Line> = prefs.all.keys.filter { it.startsWith("line.") }.sorted().map { k ->
        val (m, t) = prefs.getString(k, "")!!.split("|", limit = 2)
        Line(k.removePrefix("line."), Mark.valueOf(m), t)
    }

    fun long(key: String): Long = prefs.getLong(key, 0)
    fun setLong(key: String, v: Long) = prefs.edit().putLong(key, v).commit().let { }

    fun clear() = prefs.edit().clear().commit().let { }
}
