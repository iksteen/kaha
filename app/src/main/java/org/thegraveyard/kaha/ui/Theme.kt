package org.thegraveyard.kaha.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import org.thegraveyard.kaha.R

/** Kahawai's deep-water palette, name for name from its web client. */
object Sea {
    val bg = Color(0xFF0B1416)
    val surface = Color(0xFF111D20)
    val raised = Color(0xFF16262A)
    val line = Color(0xFF22383C)
    val text = Color(0xFFD9E6E6)
    val dim = Color(0xFF7D979A)
    val teal = Color(0xFF5FC8B7)
    val tealDim = Color(0xFF2E5F58)
    val sand = Color(0xFFDCB877)
    val warn = Color(0xFFD98D7A)
}

@OptIn(ExperimentalTextApi::class)
private val Outfit = FontFamily(
    listOf(400, 500, 600).map {
        Font(R.font.outfit, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
    },
)

@Composable
fun KahaTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Sea.teal, onPrimary = Sea.bg, primaryContainer = Sea.tealDim, onPrimaryContainer = Sea.text,
        secondary = Sea.sand, onSecondary = Sea.bg, secondaryContainer = Sea.tealDim, onSecondaryContainer = Sea.text,
        tertiary = Sea.sand, onTertiary = Sea.bg, error = Sea.warn, onError = Sea.bg,
        background = Sea.bg, onBackground = Sea.text, surface = Sea.bg, onSurface = Sea.text,
        surfaceVariant = Sea.raised, onSurfaceVariant = Sea.dim, outline = Sea.dim, outlineVariant = Sea.line,
        surfaceContainerLowest = Sea.bg, surfaceContainerLow = Sea.surface, surfaceContainer = Sea.surface,
        surfaceContainerHigh = Sea.raised, surfaceContainerHighest = Sea.raised,
    ),
    typography = Typography().run {
        fun TextStyle.outfit(weight: Int? = null) = copy(fontFamily = Outfit, fontWeight = weight?.let(::FontWeight) ?: fontWeight)
        copy(
            headlineLarge = headlineLarge.outfit(600), headlineMedium = headlineMedium.outfit(600), headlineSmall = headlineSmall.outfit(600),
            titleLarge = titleLarge.outfit(600), titleMedium = titleMedium.outfit(500), titleSmall = titleSmall.outfit(500),
            bodyLarge = bodyLarge.outfit(), bodyMedium = bodyMedium.outfit(), bodySmall = bodySmall.outfit(),
            labelLarge = labelLarge.outfit(500), labelMedium = labelMedium.outfit(500), labelSmall = labelSmall.outfit(500),
        )
    },
    content = content,
)
