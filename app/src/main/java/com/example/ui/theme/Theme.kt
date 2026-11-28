package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

data class ChatPalette(
    val outgoingBubble: Color,
    val incomingBubble: Color,
    val chatBackdropTop: Color,
    val chatBackdropBottom: Color,
    val appBackdropTop: Color,
    val appBackdropBottom: Color,
    val readTick: Color,
    val onlineDot: Color,
    val subtleCard: Color,
)

val LocalChatPalette = staticCompositionLocalOf {
    ChatPalette(
        outgoingBubble = OutgoingBubbleLight,
        incomingBubble = IncomingBubbleLight,
        chatBackdropTop = ChatBackdropLightTop,
        chatBackdropBottom = ChatBackdropLightBottom,
        appBackdropTop = Color(0xFFF3EFFE),
        appBackdropBottom = Color(0xFFEAF1FF),
        readTick = ReadTickBlue,
        onlineDot = OnlineBluePurple,
        subtleCard = SurfaceVariantLight,
    )
}

private val LightColorScheme = lightColorScheme(
    primary = IndigoPrimary,
    onPrimary = IndigoOnPrimary,
    primaryContainer = IndigoContainerLight,
    onPrimaryContainer = IndigoOnContainerLight,
    secondary = BlueSecondaryLight,
    onSecondary = Color.White,
    secondaryContainer = BlueContainerLight,
    onSecondaryContainer = InkPrimary,
    tertiary = VioletTertiaryLight,
    background = SoftPeriwinkleBg,
    onBackground = InkPrimary,
    surface = SoftLavenderSurface,
    onSurface = InkPrimary,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = InkSecondary,
    outline = OutlineLight,
    error = ErrorCrimson,
)

private val DarkColorScheme = darkColorScheme(
    primary = IndigoPrimaryDark,
    onPrimary = IndigoOnPrimaryDark,
    primaryContainer = IndigoContainerDark,
    onPrimaryContainer = IndigoOnContainerDark,
    secondary = BlueSecondaryDark,
    onSecondary = Color(0xFF0A1D3D),
    secondaryContainer = BlueContainerDark,
    onSecondaryContainer = InkDarkPrimary,
    tertiary = VioletTertiaryDark,
    background = DeepNavyBg,
    onBackground = InkDarkPrimary,
    surface = DeepIndigoSurface,
    onSurface = InkDarkPrimary,
    surfaceVariant = DeepIndigoElevated,
    onSurfaceVariant = InkDarkSecondary,
    outline = OutlineDark,
    error = Color(0xFFF87171),
)

private val CowBayShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
)

@Composable
fun CowBayChatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val chatPalette = if (darkTheme) {
        ChatPalette(
            outgoingBubble = OutgoingBubbleDark,
            incomingBubble = IncomingBubbleDark,
            chatBackdropTop = ChatBackdropDarkTop,
            chatBackdropBottom = ChatBackdropDarkBottom,
            appBackdropTop = Color(0xFF151236),
            appBackdropBottom = Color(0xFF0D1733),
            readTick = Color(0xFF60A5FA),
            onlineDot = OnlineBluePurple,
            subtleCard = DeepIndigoElevated,
        )
    } else {
        ChatPalette(
            outgoingBubble = OutgoingBubbleLight,
            incomingBubble = IncomingBubbleLight,
            chatBackdropTop = ChatBackdropLightTop,
            chatBackdropBottom = ChatBackdropLightBottom,
            appBackdropTop = Color(0xFFF3EFFE),
            appBackdropBottom = Color(0xFFEAF1FF),
            readTick = ReadTickBlue,
            onlineDot = OnlineBluePurple,
            subtleCard = SurfaceVariantLight,
        )
    }

    CompositionLocalProvider(LocalChatPalette provides chatPalette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = CowBayShapes,
            content = content,
        )
    }
}
