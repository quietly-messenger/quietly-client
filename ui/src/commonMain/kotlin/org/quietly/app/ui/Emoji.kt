package org.quietly.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * Inter draws a plain heart or arrow for characters that are also emoji. A phone picks the coloured one by itself, a
 * computer has to be told which font to take.
 */
internal expect val emojiFont: FontFamily?

/** Gives characters that ask for their emoji form to [emojiFont]. */
internal fun AnnotatedString.withEmojiFont(): AnnotatedString {
    val font = emojiFont
    if (font == null || '\uFE0F' !in text) return this
    return buildAnnotatedString {
        append(this@withEmojiFont)
        var at = text.indexOf('\uFE0F')
        while (at > 0) {
            addStyle(SpanStyle(fontFamily = font), at - 1, at + 1)
            at = text.indexOf('\uFE0F', at + 1)
        }
    }
}

object Emoji {
    val quick = listOf("👍", "❤️", "😂", "😮", "😢", "🔥")

    val all: List<String> by lazy {
        (
            "😀 😃 😄 😁 😆 😅 🤣 😂 🙂 🙃 😉 😊 😇 🥰 😍 🤩 😘 😗 😚 😙 🥲 😋 😛 😜 🤪 😝 🤑 🤗 🤭 🫢 🫣 🤫 🤔 🫡 🤐 🤨 😐 😑 😶 🫥 😏 😒 🙄 😬 🤥 😌 😔 😪 🤤 😴 " +
                "😷 🤒 🤕 🤢 🤮 🤧 🥵 🥶 🥴 😵 🤯 🤠 🥳 🥸 😎 🤓 🧐 😕 🫤 😟 🙁 😮 😯 😲 😳 🥺 🥹 😦 😧 😨 😰 😥 😢 😭 😱 😖 😣 😞 😓 😩 😫 🥱 😤 😡 😠 🤬 😈 👿 💀 💩 🤡 👻 👽 🤖 " +
                "😺 😸 😹 😻 😼 😽 🙀 😿 😾 🙈 🙉 🙊 " +
                "👋 🤚 🖐️ ✋ 🖖 🫱 🫲 👌 🤌 🤏 ✌️ 🤞 🫰 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ 👍 👎 ✊ 👊 🤛 🤜 👏 🙌 🫶 👐 🤲 🤝 🙏 ✍️ 💅 🤳 💪 👀 👁️ 👄 🧠 👶 🧒 👦 👧 🧑 👨 👩 🧓 👴 👵 🙍 🙎 🙅 🙆 💁 🙋 🙇 🤦 🤷 🏃 💃 🕺 " +
                "❤️ 🧡 💛 💚 💙 🩵 💜 🤎 🖤 🩶 🤍 💔 ❣️ 💕 💞 💓 💗 💖 💘 💝 💌 💯 💢 💥 💫 💦 💨 🕳️ 💬 💤 " +
                "🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🐔 🐧 🐦 🐤 🦆 🦅 🦉 🦇 🐺 🐗 🐴 🦄 🐝 🐛 🦋 🐌 🐞 🐜 🕷️ 🐢 🐍 🦎 🐙 🦀 🐠 🐟 🐬 🐳 🦈 🐊 🐘 🦒 🐄 🐎 🐖 🐑 🐐 🦌 🐕 🐈 🐓 🕊️ 🐇 🦔 " +
                "🌵 🎄 🌲 🌳 🌴 🌱 🌿 ☘️ 🍀 🍁 🍂 🍃 🍄 🌾 💐 🌷 🌹 🥀 🌺 🌸 🌼 🌻 🌞 🌝 🌚 🌙 ⭐ 🌟 ✨ ⚡ ☄️ 🔥 🌪️ 🌈 ☀️ ⛅ ☁️ 🌧️ ⛈️ ❄️ ☃️ ⛄ 🌊 💧 ☔ " +
                "🍏 🍎 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🫐 🍒 🍑 🥭 🍍 🥥 🥝 🍅 🥑 🍆 🥔 🥕 🌽 🌶️ 🥒 🥦 🧄 🧅 🥜 🍞 🥐 🥖 🥨 🧀 🥚 🍳 🥞 🥓 🍗 🍖 🌭 🍔 🍟 🍕 🥪 🌮 🌯 🥗 🍝 🍜 🍲 🍣 🍱 🥟 🍤 🍙 🍚 🍦 🍩 🍪 🎂 🍰 🧁 🥧 🍫 🍬 🍭 🍯 🥛 ☕ 🍵 🧃 🥤 🍺 🍻 🥂 🍷 🥃 🍸 🍹 🍾 🧊 " +
                "⚽ 🏀 🏈 ⚾ 🎾 🏐 🏉 🎱 🏓 🏸 🥅 🏒 ⛳ 🏹 🎣 🥊 🛹 ⛸️ 🎿 🏂 🏋️ 🚴 🏊 🏆 🥇 🥈 🥉 🎫 🎪 🎭 🎨 🎬 🎤 🎧 🎼 🎹 🥁 🎷 🎺 🎸 🎻 🎲 ♟️ 🎯 🎳 🎮 🧩 " +
                "🚗 🚕 🚌 🚎 🏎️ 🚓 🚑 🚒 🚚 🚜 🛵 🏍️ 🚲 🛴 🚨 🚂 🚆 🚇 🚊 ✈️ 🛫 🛬 🚀 🚁 ⛵ 🚤 🚢 ⚓ ⛽ 🚧 🚦 🗺️ 🗽 🗼 🏰 🏟️ 🎡 🎢 ⛲ 🏖️ 🏝️ 🌋 ⛰️ 🏕️ ⛺ 🏠 🏡 🏢 🏥 🏦 🏨 🏫 ⛪ 🌅 🌆 🌃 🌉 " +
                "⌚ 📱 💻 ⌨️ 🖥️ 🖨️ 🖱️ 💾 💿 📷 📹 🎥 📞 📺 📻 ⏰ ⌛ ⏳ 🔋 🔌 💡 🔦 🕯️ 💸 💵 💳 💎 ⚖️ 🔧 🔨 ⚙️ 🧲 🔫 💣 🔪 🛡️ 🔮 🧿 💊 💉 🩺 🧬 🦠 🧹 🧺 🧻 🚽 🚿 🛁 🔑 🚪 🪑 🛋️ 🛏️ 🧸 🖼️ 🛍️ 🎁 🎈 🎉 🎊 ✉️ 📩 📦 📄 📅 📈 📉 📌 📎 ✂️ 📝 ✏️ 🔍 🔒 🔓 " +
                "✅ ❌ ❓ ❗ ⚠️ 🚫 ♻️ ➕ ➖ ➡️ ⬅️ ⬆️ ⬇️ 🔄 🔔 🔕 🎵 🎶 ☮️ ✝️ ☪️ ✡️ ☯️ ♾️ 🆗 🆒 🆘 🔴 🟠 🟡 🟢 🔵 🟣 ⚫ ⚪ 🏁 🏳️ 🏴 🏳️‍🌈 🇺🇦 🇪🇺 🇵🇱 🇩🇪 🇫🇷 🇬🇧 🇺🇸 🇨🇦 🇪🇸 🇮🇹 🇨🇿 🇱🇹 🇱🇻 🇪🇪 🇬🇪 🇲🇩"
            ).split(' ').distinct()
    }

    /** How many emoji the text holds, or 0 if there is anything else in it. */
    fun count(text: String): Int {
        val points = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            val high = text[i]
            if (high.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                points += 0x10000 + ((high.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
                i += 2
            } else {
                points += high.code
                i++
            }
        }
        var count = 0
        var at = 0
        while (at < points.size) {
            val p = points[at]
            when {
                isFlag(p) && at + 1 < points.size && isFlag(points[at + 1]) -> at += 2
                isPicture(p) -> {
                    at++
                    while (at < points.size) {
                        if (points[at] == 0xFE0F || points[at] in 0x1F3FB..0x1F3FF) {
                            at++
                        } else if (points[at] == 0x200D && at + 1 < points.size && isPicture(points[at + 1])) {
                            at += 2
                        } else {
                            break
                        }
                    }
                }
                else -> return 0
            }
            count++
        }
        return count
    }

    private fun isFlag(p: Int) = p in 0x1F1E6..0x1F1FF
    private fun isPicture(p: Int) = p in 0x1F170..0x1F1E5 || p in 0x1F200..0x1F2FF || p in 0x1F300..0x1FAFF || p in 0x2600..0x27BF || p in 0x2B00..0x2BFF || p in 0x2190..0x21FF || p in 0x2300..0x23FF || p == 0x1F004 || p == 0x1F0CF
}

/** The whole set in a sheet. */
@Composable
fun EmojiGrid(onPick: (String) -> Unit) = Column(Modifier.fillMaxWidth()) {
    LazyVerticalGrid(
        GridCells.Adaptive(44.dp),
        Modifier.fillMaxWidth().heightIn(max = 340.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
    ) {
        items(Emoji.all, key = { it }) { e ->
            Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { onPick(e) }, Alignment.Center) {
                Txt(e, style = Q.t.body.copy(fontSize = 26.dp.fixedSp(), lineHeight = 30.dp.fixedSp()), lines = 1)
            }
        }
    }
}
