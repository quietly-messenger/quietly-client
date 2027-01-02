package org.quietly.app

import org.quietly.app.core.Stage
import org.quietly.app.ui.Look
import org.quietly.app.ui.TextScale
import org.quietly.app.ui.ThemeChoice
import java.util.Locale

/** The language of a new installation. Afterwards it is a setting. */
fun speaksUkrainian() = Locale.getDefault().language == "uk"

fun RealCore.look(): Look = small.content.let {
    Look(ThemeChoice.entries.getOrElse(it.theme) { ThemeChoice.SYSTEM }, TextScale.entries.getOrElse(it.scale) { TextScale.DEFAULT }, it.english ?: !speaksUkrainian())
}

fun RealCore.save(look: Look) = small.change(write = stage.value is Stage.Open) { copy(theme = look.theme.ordinal, scale = look.scale.ordinal, english = look.english) }
