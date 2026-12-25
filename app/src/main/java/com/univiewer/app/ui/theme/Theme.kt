package com.univiewer.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.univiewer.app.text.TokenType

private val LightColors = lightColorScheme(
    primary = Color(0xFF2F5D50),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD3EBDD),
    onPrimaryContainer = Color(0xFF0C2E24),
    secondary = Color(0xFF8A5A2B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFE0C2),
    onSecondaryContainer = Color(0xFF2E1500),
    tertiary = Color(0xFF4C6358),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCFE9DA),
    onTertiaryContainer = Color(0xFF092016),
    background = Color(0xFFF8F6F0),
    onBackground = Color(0xFF1B1C19),
    surface = Color(0xFFFFFBF5),
    onSurface = Color(0xFF1B1C19),
    surfaceVariant = Color(0xFFEDE9DF),
    onSurfaceVariant = Color(0xFF4B4A44),
    outline = Color(0xFF7C7B73),
    outlineVariant = Color(0xFFD5D1C7),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBF8F1),
    surfaceContainer = Color(0xFFF5F2EA),
    surfaceContainerHigh = Color(0xFFEFECE3),
    surfaceContainerHighest = Color(0xFFE9E6DC),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8FD4B8),
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF17493D),
    onPrimaryContainer = Color(0xFFAEF2D6),
    secondary = Color(0xFFE6B88A),
    onSecondary = Color(0xFF452B10),
    secondaryContainer = Color(0xFF5E4123),
    onSecondaryContainer = Color(0xFFFFDDBD),
    tertiary = Color(0xFFB3CCC0),
    onTertiary = Color(0xFF1E352B),
    tertiaryContainer = Color(0xFF354B41),
    onTertiaryContainer = Color(0xFFCFE9DA),
    background = Color(0xFF121512),
    onBackground = Color(0xFFE2E3DD),
    surface = Color(0xFF191C19),
    onSurface = Color(0xFFE2E3DD),
    surfaceVariant = Color(0xFF3F4944),
    onSurfaceVariant = Color(0xFFBFC9C3),
    outline = Color(0xFF89938D),
    outlineVariant = Color(0xFF3F4944),
    surfaceContainerLowest = Color(0xFF0C0F0D),
    surfaceContainerLow = Color(0xFF191C19),
    surfaceContainer = Color(0xFF1D201D),
    surfaceContainerHigh = Color(0xFF272B28),
    surfaceContainerHighest = Color(0xFF323633),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6)
)

@Immutable
data class SyntaxColors(
    val keyword: Color,
    val type: Color,
    val string: Color,
    val comment: Color,
    val number: Color,
    val preprocessor: Color,
    val function: Color,
    val tag: Color,
    val attribute: Color
) {
    fun colorFor(type: TokenType): Color = when (type) {
        TokenType.KEYWORD -> keyword
        TokenType.TYPE -> this.type
        TokenType.STRING -> string
        TokenType.COMMENT -> comment
        TokenType.NUMBER -> number
        TokenType.PREPROCESSOR -> preprocessor
        TokenType.FUNCTION -> function
        TokenType.TAG -> tag
        TokenType.ATTRIBUTE -> attribute
    }
}

private val LightSyntax = SyntaxColors(
    keyword = Color(0xFF1F4E9C),
    type = Color(0xFF0B7285),
    string = Color(0xFFB23A48),
    comment = Color(0xFF6B7A5E),
    number = Color(0xFFB45309),
    preprocessor = Color(0xFF8E3AA8),
    function = Color(0xFF0B5FA5),
    tag = Color(0xFFB23A48),
    attribute = Color(0xFF8A6D1F)
)

private val DarkSyntax = SyntaxColors(
    keyword = Color(0xFF8AB4F8),
    type = Color(0xFF7FDBCA),
    string = Color(0xFFF29E9E),
    comment = Color(0xFF9BB38A),
    number = Color(0xFFF4B183),
    preprocessor = Color(0xFFD8A8F0),
    function = Color(0xFF8CC8FF),
    tag = Color(0xFFFF9E9E),
    attribute = Color(0xFFE8CF8A)
)

val LocalSyntaxColors = staticCompositionLocalOf { LightSyntax }

@Composable
fun UniViewerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    CompositionLocalProvider(LocalSyntaxColors provides if (darkTheme) DarkSyntax else LightSyntax) {
        MaterialTheme(colorScheme = colorScheme, content = content)
    }
}