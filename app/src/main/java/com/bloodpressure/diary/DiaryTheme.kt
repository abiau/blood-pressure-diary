package com.bloodpressure.diary

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val LightColors = lightColorScheme(
    primary = Color(0xFF284ABA),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE2EAFF),
    onPrimaryContainer = Color(0xFF19388E),
    background = Color(0xFFF2F4F9),
    onBackground = Color(0xFF171C2A),
    surface = Color.White,
    onSurface = Color(0xFF171C2A),
    onSurfaceVariant = Color(0xFF565E71),
    surfaceVariant = Color(0xFFE8ECF5),
    surfaceContainer = Color(0xFFF0F2F8),
    surfaceContainerHigh = Color(0xFFE8ECF5),
    outline = Color(0xFF747D92),
    outlineVariant = Color(0xFFD6DCE8),
    error = Color(0xFFAD304A),
    onError = Color.White
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB3C5FF),
    onPrimary = Color(0xFF142B70),
    primaryContainer = Color(0xFF233970),
    onPrimaryContainer = Color(0xFFDBE4FF),
    background = Color(0xFF11141D),
    onBackground = Color(0xFFF0F2FA),
    surface = Color(0xFF1B2030),
    onSurface = Color(0xFFF0F2FA),
    onSurfaceVariant = Color(0xFFB5BED2),
    surfaceVariant = Color(0xFF292F43),
    surfaceContainer = Color(0xFF202638),
    surfaceContainerHigh = Color(0xFF2A3248),
    outline = Color(0xFF8E99B3),
    outlineVariant = Color(0xFF384158),
    error = Color(0xFFFFA9B7),
    onError = Color(0xFF601527)
)

private val DiaryTypography = Typography(
    headlineLarge = TextStyle(fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontSize = 23.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
)

private val DiaryShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
internal fun DiaryTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = DiaryTypography,
        shapes = DiaryShapes,
        content = content
    )
}

@Composable
internal fun DiaryPanel(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surface,
    content: @Composable () -> Unit
) {
    Surface(modifier, shape = MaterialTheme.shapes.large, color = color, content = content)
}

@Composable
internal fun diaryFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent
)

@Composable
internal fun DiaryDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = title,
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp
    )
}

internal enum class DiaryGlyph { Camera, Photo, Add, Trend, Search, More }

@Composable
internal fun DiaryIcon(
    glyph: DiaryGlyph,
    tint: Color = MaterialTheme.colorScheme.primary
) {
    Canvas(Modifier.size(20.dp)) {
        val unit = size.width / 24
        val stroke = 1.8f * unit
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun line(x: Float, y: Float, toX: Float, toY: Float) {
            drawLine(tint, point(x, y), point(toX, toY), stroke, StrokeCap.Round)
        }
        fun frame(x: Float, y: Float, width: Float, height: Float) {
            drawRoundRect(tint, point(x, y), Size(width * unit, height * unit),
                CornerRadius(2.5f * unit), style = Stroke(stroke))
        }
        when (glyph) {
            DiaryGlyph.Camera -> {
                frame(3f, 6f, 18f, 14f)
                drawCircle(tint, 3.4f * unit, point(12f, 13f), style = Stroke(stroke))
                line(9f, 3f, 15f, 3f)
            }
            DiaryGlyph.Photo -> {
                frame(3f, 4f, 18f, 16f)
                drawCircle(tint, 1.45f * unit, point(8f, 9f))
                line(4f, 16f, 10f, 12f)
                line(10f, 12f, 14f, 15f)
                line(14f, 15f, 20f, 10f)
            }
            DiaryGlyph.Add -> {
                line(12f, 5f, 12f, 19f)
                line(5f, 12f, 19f, 12f)
            }
            DiaryGlyph.Trend -> {
                line(3f, 17f, 9f, 10f)
                line(9f, 10f, 14f, 13f)
                line(14f, 13f, 21f, 5f)
            }
            DiaryGlyph.Search -> {
                drawCircle(tint, 5.5f * unit, point(10f, 10f), style = Stroke(stroke))
                line(14f, 14f, 20f, 20f)
            }
            DiaryGlyph.More -> {
                listOf(5f, 12f, 19f).forEach { x -> drawCircle(tint, 1.35f * unit, point(x, 12f)) }
            }
        }
    }
}
