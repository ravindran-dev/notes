// SPDX-License-Identifier: MIT
package org.dmon.notes.data

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.dmon.notes.R
import org.json.JSONObject

data class DmonPalette(
    val id: String,
    val name: String,
    val isLight: Boolean,
    val bg0: Color,
    val bg1: Color,
    val surface: Color,
    val elevated: Color,
    val border: Color,
    val fg: Color,
    val fg2: Color,
    val fg3: Color,
    val accent: Color,
    val onAccent: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
    val info: Color,
    val magenta: Color,
    val cyan: Color
) {
    val accentInk: Color get() = readable(accent)
    val warningInk: Color get() = readable(warning)
    val errorInk: Color get() = readable(error)
    val successInk: Color get() = readable(success)

    fun swatch(key: String): Color = when (key) {
        "lime" -> accent
        "blue" -> info
        "amber" -> warning
        "mint" -> success
        "rose" -> error
        "violet" -> magenta
        "cyan" -> cyan
        else -> accent
    }

    fun readable(shade: Color): Color {
        val bgLum = elevated.luminance()
        for (step in 0..20) {
            val candidate = lerp(shade, fg, step / 20f)
            val cLum = candidate.luminance()
            val contrast = (maxOf(cLum, bgLum) + 0.05f) / (minOf(cLum, bgLum) + 0.05f)
            if (contrast >= 4.5f) return candidate
        }
        return fg
    }
}

val JetBrainsMonoFamily = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
    Font(R.font.jetbrains_mono_semibold, FontWeight.SemiBold),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold)
)

object ThemeManager {
    private val themeOrder = listOf(
        "void", "amoled", "aurora", "carbon", "cyberpunk", "dune",
        "dusk", "ember", "frost", "clay", "minimal", "mono"
    )

    private fun parseColor(hex: String?, fallback: Long): Color {
        return try {
            if (hex.isNullOrBlank()) Color(fallback)
            else Color(android.graphics.Color.parseColor(hex))
        } catch (_: Throwable) {
            Color(fallback)
        }
    }

    fun fromJsonString(raw: String): DmonPalette? {
        return try {
            fromJsonObject(JSONObject(raw))
        } catch (_: Throwable) {
            null
        }
    }

    fun fromJsonObject(root: JSONObject): DmonPalette? {
        return try {
            val colors = root.optJSONObject("colors") ?: return null
            val id = root.optString("id", "desktop")
            DmonPalette(
                id = id,
                name = root.optString("name", id),
                isLight = root.optString("mode", "dark") == "light",
                bg0 = parseColor(colors.optString("bg0"), 0xFF090B0E),
                bg1 = parseColor(colors.optString("bg1"), 0xFF101419),
                surface = parseColor(colors.optString("surface"), 0xFF181D24),
                elevated = parseColor(colors.optString("elevated"), 0xFF222831),
                border = parseColor(colors.optString("border"), 0xFF2A323C),
                fg = parseColor(colors.optString("fg"), 0xFFF4F6F8),
                fg2 = parseColor(colors.optString("fg2"), 0xFFA4ADB8),
                fg3 = parseColor(colors.optString("fg3"), 0xFF9AA1AA),
                accent = parseColor(colors.optString("accent"), 0xFFB8F53D),
                onAccent = parseColor(colors.optString("on_accent"), 0xFF0B1003),
                success = parseColor(colors.optString("success"), 0xFF48D597),
                warning = parseColor(colors.optString("warning"), 0xFFF5C451),
                error = parseColor(colors.optString("error"), 0xFFF87171),
                info = parseColor(colors.optString("info"), 0xFF79AAFF),
                magenta = parseColor(colors.optString("magenta"), 0xFFC49BFF),
                cyan = parseColor(colors.optString("cyan"), 0xFF5FD7E6)
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun loadThemes(context: Context): List<DmonPalette> {
        val list = mutableListOf<DmonPalette>()
        for (id in themeOrder) {
            try {
                val raw = context.assets.open("$id.json").bufferedReader().use { it.readText() }
                fromJsonString(raw)?.let { list.add(it) }
            } catch (_: Throwable) {
            }
        }
        return if (list.isNotEmpty()) list else listOf(defaultVoid())
    }

    fun defaultVoid() = DmonPalette(
        id = "void", name = "Dmon Void", isLight = false,
        bg0 = Color(0xFF090B0E), bg1 = Color(0xFF101419),
        surface = Color(0xFF181D24), elevated = Color(0xFF222831),
        border = Color(0xFF2A323C), fg = Color(0xFFF4F6F8),
        fg2 = Color(0xFFA4ADB8), fg3 = Color(0xFF9AA1AA),
        accent = Color(0xFFB8F53D), onAccent = Color(0xFF0B1003),
        success = Color(0xFF48D597), warning = Color(0xFFF5C451),
        error = Color(0xFFF87171), info = Color(0xFF79AAFF),
        magenta = Color(0xFFC49BFF), cyan = Color(0xFF5FD7E6)
    )
}
