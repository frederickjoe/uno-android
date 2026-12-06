package com.hfq.uno.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object UnoColors {
    val Board = Color(0xFF08111F)
    val BoardDeep = Color(0xFF040A13)
    val Panel = Color(0xFF111D30)
    val PanelLight = Color(0xFF1B2A42)
    val TextPrimary = Color(0xFFF5F7FB)
    val TextSecondary = Color(0xFF9FB0C8)
    val Gold = Color(0xFFFFD166)
    val GoldDeep = Color(0xFFE0A800)
    val Danger = Color(0xFFE63946)
    val Success = Color(0xFF44CF7A)
    val Red = Color(0xFFE63946)
    val Yellow = Color(0xFFF4C430)
    val Green = Color(0xFF2A9D5C)
    val Blue = Color(0xFF2D6CDF)
    val Wild = Color(0xFF20242E)
    val CardWhite = Color(0xFFFFFBF1)
    val CardInk = Color(0xFF18202B)
    val CardBack = Color(0xFF152238)
}

private val scheme = darkColorScheme(
    primary = UnoColors.Gold,
    onPrimary = Color(0xFF241A00),
    secondary = UnoColors.GoldDeep,
    onSecondary = Color(0xFF241A00),
    background = UnoColors.Board,
    onBackground = UnoColors.TextPrimary,
    surface = UnoColors.Panel,
    onSurface = UnoColors.TextPrimary,
    surfaceVariant = UnoColors.PanelLight,
    onSurfaceVariant = UnoColors.TextSecondary,
    error = UnoColors.Danger,
    onError = Color(0xFF2B0806),
)

private val typography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Black,
        fontSize = 32.sp,
        letterSpacing = 4.sp,
    ),
    titleMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 17.sp),
    bodyMedium = TextStyle(fontSize = 13.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 14.sp),
)

@Composable
fun UnoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}

fun unoColor(color: com.hfq.uno.engine.UnoColor): Color = when (color) {
    com.hfq.uno.engine.UnoColor.RED -> UnoColors.Red
    com.hfq.uno.engine.UnoColor.YELLOW -> UnoColors.Yellow
    com.hfq.uno.engine.UnoColor.GREEN -> UnoColors.Green
    com.hfq.uno.engine.UnoColor.BLUE -> UnoColors.Blue
    com.hfq.uno.engine.UnoColor.WILD -> UnoColors.Wild
}
