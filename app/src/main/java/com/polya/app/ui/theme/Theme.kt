package com.polya.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.polya.app.R

object P {
    val Bg = Color(0xFF111315)
    val Surface = Color(0xFF191C20)
    val Raised = Color(0xFF252A30)
    val Text = Color(0xFFF4F5F7)
    val Muted = Color(0xFFB1B8C2)
    val Line = Color(0xFF343941)
    val Accent = Color(0xFFB4C7E4)
    val Dim = Color(0xFF303B4B)
    val Inverse = Color(0xFF141A22)
    val Paper = Color(0xFFF5F4F0)
    val PaperInk = Color(0xFF22262C)
    val PaperMuted = Color(0xFF656971)
    val PaperLine = Color(0xFFDFDFDB)
    val BlueInk = Color(0xFF3A5277)
    val White = Color.White
    val FontUI =
        FontFamily(
            Font(R.font.inter_regular, FontWeight.Normal),
            Font(R.font.inter_bold, FontWeight.Bold),
        )
    val FontRead = FontFamily(Font(R.font.lora_regular, FontWeight.Normal))
}

private val Colors =
    darkColorScheme(
        primary = P.Accent,
        onPrimary = P.Inverse,
        background = P.Bg,
        onBackground = P.Text,
        surface = P.Surface,
        onSurface = P.Text,
        secondary = P.Raised,
        onSecondary = P.Text,
        outline = P.Line,
        onSurfaceVariant = P.Muted,
    )

@Composable
fun PolyaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}

data class ReaderPalette(
    val bg: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val light: Boolean,
)

fun readerPalette(theme: com.polya.app.data.ReaderTheme) =
    when (theme) {
        com.polya.app.data.ReaderTheme.LIGHT ->
            ReaderPalette(P.Paper, P.PaperInk, P.PaperMuted, P.PaperLine, true)
        com.polya.app.data.ReaderTheme.SEPIA ->
            ReaderPalette(
                Color(0xFFF0E3CA),
                Color(0xFF3B3027),
                Color(0xFF75634F),
                Color(0xFFD6C7AB),
                true,
            )
        com.polya.app.data.ReaderTheme.DARK ->
            ReaderPalette(Color(0xFF111315), Color(0xFFE5E4E0), P.Muted, P.Line, false)
    }
