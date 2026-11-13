package com.haloapps.downloader.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.haloapps.downloader.data.Category
import com.haloapps.downloader.security.Verdict

val Blue = Color(0xFF007AFF)
val Grouped = Color(0xFFF2F2F7)
val Green = Color(0xFF34C759)
val Orange = Color(0xFFFF9500)
val Red = Color(0xFFFF3B30)

private val colors = lightColorScheme(
    primary = Blue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE5F0FF),
    onPrimaryContainer = Color(0xFF00326B),
    secondaryContainer = Color(0xFFE5F0FF),
    onSecondaryContainer = Color(0xFF00326B),
    background = Color.White,
    onBackground = Color(0xFF111114),
    surface = Color.White,
    onSurface = Color(0xFF111114),
    surfaceVariant = Grouped,
    onSurfaceVariant = Color(0xFF6C6C72),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Grouped,
    surfaceContainerHighest = Grouped,
    outline = Color(0xFFC7C7CC),
    outlineVariant = Color(0xFFE5E5EA),
    error = Red,
)

@Composable
fun DownloaderTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}

fun Category.icon(): ImageVector = when (this) {
    Category.VIDEO -> Icons.Rounded.Movie
    Category.AUDIO -> Icons.Rounded.MusicNote
    Category.IMAGE -> Icons.Rounded.Image
    Category.DOCUMENT -> Icons.Rounded.Description
    Category.ARCHIVE -> Icons.Rounded.FolderZip
    Category.APP -> Icons.Rounded.Android
    Category.OTHER -> Icons.AutoMirrored.Rounded.InsertDriveFile
    Category.LINK -> Icons.Rounded.Link
    Category.PAGE -> Icons.Rounded.Language
}

fun Category.tint(): Color = when (this) {
    Category.VIDEO -> Color(0xFFAF52DE)
    Category.AUDIO -> Color(0xFFFF2D55)
    Category.IMAGE -> Color(0xFF34C759)
    Category.DOCUMENT -> Blue
    Category.ARCHIVE -> Color(0xFFFF9500)
    Category.APP -> Color(0xFF30B0C7)
    Category.OTHER -> Color(0xFF8E8E93)
    Category.LINK -> Color(0xFF007AFF)
    Category.PAGE -> Color(0xFF5856D6)
}

fun Verdict.color(): Color = when (this) {
    Verdict.CLEAN -> Green
    Verdict.SUSPICIOUS -> Orange
    Verdict.DANGEROUS -> Red
}
