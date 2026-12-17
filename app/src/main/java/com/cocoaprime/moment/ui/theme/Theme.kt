package com.cocoaprime.moment.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val momentColors = darkColorScheme(
    primary = Color(0xFF83F5D6),
    onPrimary = Color(0xFF062B27),
    secondary = Color(0xFFA6C8ED),
    surface = Color(0xFF090B11),
    background = Color(0xFF090B11),
    outline = Color(0xFF72858E),
)

@Composable
fun MomentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = momentColors, typography = Typography, content = content)
}
