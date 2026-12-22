package ru.rkflash.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class Extra(val ok: Color, val okSoft: Color, val warn: Color, val warnSoft: Color, val badSoft: Color)

private val LightExtra = Extra(Color(0xFF12805C), Color(0xFFE1F4EC), Color(0xFF9A5B00), Color(0xFFFFF1DB), Color(0xFFFDE8E7))
private val DarkExtra = Extra(Color(0xFF55CFA2), Color(0xFF16342A), Color(0xFFF0B45B), Color(0xFF3A2C14), Color(0xFF402120))
val LocalExtra = staticCompositionLocalOf { LightExtra }

private val Light = lightColorScheme(
    primary = Color(0xFF2456D6), onPrimary = Color.White, primaryContainer = Color(0xFFE4EBFD), onPrimaryContainer = Color(0xFF173C99),
    background = Color(0xFFF4F5F8), onBackground = Color(0xFF171A21), surface = Color.White, onSurface = Color(0xFF171A21),
    surfaceVariant = Color(0xFFEBEDF2), onSurfaceVariant = Color(0xFF5B6272), outline = Color(0xFFC5CAD6), outlineVariant = Color(0xFFE2E5EC),
    secondaryContainer = Color(0xFFE4EBFD), onSecondaryContainer = Color(0xFF173C99), error = Color(0xFFC5322D), onError = Color.White, surfaceContainerHigh = Color.White, surfaceContainer = Color.White, surfaceContainerHighest = Color(0xFFEBEDF2),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8FAEFF), onPrimary = Color(0xFF0D2154), primaryContainer = Color(0xFF223362), onPrimaryContainer = Color(0xFFD5E0FF),
    background = Color(0xFF111318), onBackground = Color(0xFFE6E8EE), surface = Color(0xFF1A1D24), onSurface = Color(0xFFE6E8EE),
    surfaceVariant = Color(0xFF282C36), onSurfaceVariant = Color(0xFFA3AABA), outline = Color(0xFF454B5A), outlineVariant = Color(0xFF2B303B),
    secondaryContainer = Color(0xFF2B3550), onSecondaryContainer = Color(0xFFD5E0FF), error = Color(0xFFFF8A83), onError = Color(0xFF4A0B08), surfaceContainerHigh = Color(0xFF20242D), surfaceContainer = Color(0xFF1A1D24), surfaceContainerHighest = Color(0xFF282C36),
)

@Composable
fun RkTheme(dark: Boolean?, content: @Composable () -> Unit) {
    val d = dark ?: isSystemInDarkTheme()
    CompositionLocalProvider(LocalExtra provides if (d) DarkExtra else LightExtra) {
        MaterialTheme(
            colorScheme = if (d) Dark else Light,
            shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp)),
            typography = Typography(
                headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
                titleLarge = TextStyle(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
                titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
                bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp), bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
                bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp), labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
            ),
        ) { Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground, content = content) }
    }
}
