package com.guardiantour.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val SosRed = Color(0xFFD32F2F)

@Composable
fun GuardianTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) {
        darkColorScheme(primary = Color(0xFF80CBC4), error = Color(0xFFEF9A9A))
    } else {
        lightColorScheme(primary = Color(0xFF00695C), error = SosRed)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
