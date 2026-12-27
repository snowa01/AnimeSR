package com.animesr.player.ui.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Bespoke SF-Symbols-inspired fine-stroke (1.85dp rounded cap/join) iconography for the Player HUD.
 * Replaces chunky legacy filled Material icons with crisp, optical-weight cinema glyphs.
 */
object PlayerIcons {

    private val stroke = SolidColor(Color.White)

    val Back: ImageVector by lazy {
        ImageVector.Builder("MirrorBack", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 2.0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(15f, 5.5f)
                lineTo(8.5f, 12f)
                lineTo(15f, 18.5f)
            }
        }.build()
    }

    val Compare: ImageVector by lazy {
        ImageVector.Builder("MirrorCompare", 24.dp, 24.dp, 24f, 24f).apply {
            // Left rounded half (outline)
            path(
                stroke = stroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9f, 5.5f)
                horizontalLineTo(6.5f)
                curveTo(5.12f, 5.5f, 4f, 6.62f, 4f, 8f)
                verticalLineTo(16f)
                curveTo(4f, 17.38f, 5.12f, 18.5f, 6.5f, 18.5f)
                horizontalLineTo(9f)
                // Right rounded half
                moveTo(15f, 5.5f)
                horizontalLineTo(17.5f)
                curveTo(18.88f, 5.5f, 20f, 6.62f, 20f, 8f)
                verticalLineTo(16f)
                curveTo(20f, 17.38f, 18.88f, 18.5f, 17.5f, 18.5f)
                horizontalLineTo(15f)
                // Center crisp divider
                moveTo(12f, 3.5f)
                verticalLineTo(20.5f)
            }
            // Subtle inner fill accent on right side
            path(fill = SolidColor(Color(0x55FFFFFF))) {
                moveTo(14.5f, 7.2f)
                horizontalLineTo(17.2f)
                curveTo(17.8f, 7.2f, 18.3f, 7.7f, 18.3f, 8.3f)
                verticalLineTo(15.7f)
                curveTo(18.3f, 16.3f, 17.8f, 16.8f, 17.2f, 16.8f)
                horizontalLineTo(14.5f)
                close()
            }
        }.build()
    }

    val Telemetry: ImageVector by lazy {
        ImageVector.Builder("MirrorTelemetry", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3.5f, 12.5f)
                horizontalLineTo(7.2f)
                lineTo(9.6f, 6.5f)
                lineTo(13.4f, 17.5f)
                lineTo(16.0f, 10.5f)
                lineTo(17.8f, 12.5f)
                horizontalLineTo(20.5f)
            }
        }.build()
    }

    val Sliders: ImageVector by lazy {
        ImageVector.Builder("MirrorSliders", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round
            ) {
                // Top track
                moveTo(4f, 7.5f)
                horizontalLineTo(8.5f)
                moveTo(13.5f, 7.5f)
                horizontalLineTo(20f)
                // Bottom track
                moveTo(4f, 16.5f)
                horizontalLineTo(10.5f)
                moveTo(15.5f, 16.5f)
                horizontalLineTo(20f)
            }
            // Top knob circle
            path(stroke = stroke, strokeLineWidth = 1.75f) {
                moveTo(11f, 5.2f)
                arcTo(2.3f, 2.3f, 0f, true, true, 10.99f, 5.2f)
                close()
                // Bottom knob circle
                moveTo(13f, 14.2f)
                arcTo(2.3f, 2.3f, 0f, true, true, 12.99f, 14.2f)
                close()
            }
        }.build()
    }

    val Unlock: ImageVector by lazy {
        ImageVector.Builder("MirrorUnlock", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Rounded body
                moveTo(6.5f, 11f)
                horizontalLineTo(17.5f)
                curveTo(18.6f, 11f, 19.5f, 11.9f, 19.5f, 13f)
                verticalLineTo(18f)
                curveTo(19.5f, 19.1f, 18.6f, 20f, 17.5f, 20f)
                horizontalLineTo(6.5f)
                curveTo(5.4f, 20f, 4.5f, 19.1f, 4.5f, 18f)
                verticalLineTo(13f)
                curveTo(4.5f, 11.9f, 5.4f, 11f, 6.5f, 11f)
                close()
                // Open shackle
                moveTo(8.5f, 11f)
                verticalLineTo(7.8f)
                curveTo(8.5f, 5.8f, 10.0f, 4.3f, 12f, 4.3f)
                curveTo(13.6f, 4.3f, 14.9f, 5.3f, 15.3f, 6.7f)
            }
        }.build()
    }

    val Lock: ImageVector by lazy {
        ImageVector.Builder("MirrorLock", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6.5f, 11f)
                horizontalLineTo(17.5f)
                curveTo(18.6f, 11f, 19.5f, 11.9f, 19.5f, 13f)
                verticalLineTo(18f)
                curveTo(19.5f, 19.1f, 18.6f, 20f, 17.5f, 20f)
                horizontalLineTo(6.5f)
                curveTo(5.4f, 20f, 4.5f, 19.1f, 4.5f, 18f)
                verticalLineTo(13f)
                curveTo(4.5f, 11.9f, 5.4f, 11f, 6.5f, 11f)
                close()
                moveTo(8.5f, 11f)
                verticalLineTo(7.8f)
                curveTo(8.5f, 5.8f, 10.0f, 4.3f, 12f, 4.3f)
                curveTo(14.0f, 4.3f, 15.5f, 5.8f, 15.5f, 7.8f)
                verticalLineTo(11f)
            }
        }.build()
    }

    val SeekBack10: ImageVector by lazy {
        ImageVector.Builder("MirrorBack10", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Counter-clockwise arc arrow
                moveTo(8.2f, 6.4f)
                lineTo(11.3f, 3.8f)
                moveTo(8.2f, 6.4f)
                lineTo(11.3f, 9.0f)
                moveTo(9.0f, 6.4f)
                horizontalLineTo(12.2f)
                curveTo(16.1f, 6.4f, 19.2f, 9.5f, 19.2f, 13.4f)
                curveTo(19.2f, 17.3f, 16.1f, 20.4f, 12.2f, 20.4f)
                curveTo(8.3f, 20.4f, 5.2f, 17.3f, 5.2f, 13.4f)
                curveTo(5.2f, 12.2f, 5.5f, 11.1f, 6.0f, 10.1f)
            }
            // Crisp minimal "10" inside
            path(
                stroke = stroke,
                strokeLineWidth = 1.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // '1'
                moveTo(9.6f, 11.4f)
                verticalLineTo(15.6f)
                // '0'
                moveTo(13.6f, 11.3f)
                curveTo(14.6f, 11.3f, 15.2f, 12.2f, 15.2f, 13.5f)
                curveTo(15.2f, 14.8f, 14.6f, 15.7f, 13.6f, 15.7f)
                curveTo(12.6f, 15.7f, 12.0f, 14.8f, 12.0f, 13.5f)
                curveTo(12.0f, 12.2f, 12.6f, 11.3f, 13.6f, 11.3f)
                close()
            }
        }.build()
    }

    val SeekForward10: ImageVector by lazy {
        ImageVector.Builder("MirrorFwd10", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Clockwise arc arrow
                moveTo(15.8f, 6.4f)
                lineTo(12.7f, 3.8f)
                moveTo(15.8f, 6.4f)
                lineTo(12.7f, 9.0f)
                moveTo(15.0f, 6.4f)
                horizontalLineTo(11.8f)
                curveTo(7.9f, 6.4f, 4.8f, 9.5f, 4.8f, 13.4f)
                curveTo(4.8f, 17.3f, 7.9f, 20.4f, 11.8f, 20.4f)
                curveTo(15.7f, 20.4f, 18.8f, 17.3f, 18.8f, 13.4f)
                curveTo(18.8f, 12.2f, 18.5f, 11.1f, 18.0f, 10.1f)
            }
            path(
                stroke = stroke,
                strokeLineWidth = 1.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9.6f, 11.4f)
                verticalLineTo(15.6f)
                moveTo(13.6f, 11.3f)
                curveTo(14.6f, 11.3f, 15.2f, 12.2f, 15.2f, 13.5f)
                curveTo(15.2f, 14.8f, 14.6f, 15.7f, 13.6f, 15.7f)
                curveTo(12.6f, 15.7f, 12.0f, 14.8f, 12.0f, 13.5f)
                curveTo(12.0f, 12.2f, 12.6f, 11.3f, 13.6f, 11.3f)
                close()
            }
        }.build()
    }

    val Camera: ImageVector by lazy {
        ImageVector.Builder("MirrorCamera", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4.5f, 8.5f)
                curveTo(4.5f, 7.4f, 5.4f, 6.5f, 6.5f, 6.5f)
                horizontalLineTo(8.3f)
                lineTo(9.6f, 4.7f)
                curveTo(9.9f, 4.3f, 10.4f, 4.0f, 10.9f, 4.0f)
                horizontalLineTo(13.1f)
                curveTo(13.6f, 4.0f, 14.1f, 4.3f, 14.4f, 4.7f)
                lineTo(15.7f, 6.5f)
                horizontalLineTo(17.5f)
                curveTo(18.6f, 6.5f, 19.5f, 7.4f, 19.5f, 8.5f)
                verticalLineTo(17.2f)
                curveTo(19.5f, 18.3f, 18.6f, 19.2f, 17.5f, 19.2f)
                horizontalLineTo(6.5f)
                curveTo(5.4f, 19.2f, 4.5f, 18.3f, 4.5f, 17.2f)
                close()
                // Lens circle
                moveTo(12f, 9.6f)
                arcTo(3.2f, 3.2f, 0f, true, true, 11.99f, 9.6f)
                close()
            }
        }.build()
    }

    val Subtitles: ImageVector by lazy {
        ImageVector.Builder("MirrorSubtitles", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4.2f, 6.0f)
                horizontalLineTo(19.8f)
                curveTo(20.6f, 6.0f, 21.2f, 6.6f, 21.2f, 7.4f)
                verticalLineTo(16.6f)
                curveTo(21.2f, 17.4f, 20.6f, 18.0f, 19.8f, 18.0f)
                horizontalLineTo(4.2f)
                curveTo(3.4f, 18.0f, 2.8f, 17.4f, 2.8f, 16.6f)
                verticalLineTo(7.4f)
                curveTo(2.8f, 6.6f, 3.4f, 6.0f, 4.2f, 6.0f)
                close()
                // Clean caption lines
                moveTo(6.8f, 12.2f)
                horizontalLineTo(12.2f)
                moveTo(15.0f, 12.2f)
                horizontalLineTo(17.2f)
                moveTo(6.8f, 15.0f)
                horizontalLineTo(9.6f)
                moveTo(12.4f, 15.0f)
                horizontalLineTo(17.2f)
            }
        }.build()
    }

    val Pip: ImageVector by lazy {
        ImageVector.Builder("MirrorPip", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4.5f, 5.8f)
                horizontalLineTo(19.5f)
                curveTo(20.4f, 5.8f, 21.0f, 6.5f, 21.0f, 7.3f)
                verticalLineTo(16.7f)
                curveTo(21.0f, 17.5f, 20.4f, 18.2f, 19.5f, 18.2f)
                horizontalLineTo(4.5f)
                curveTo(3.6f, 18.2f, 3.0f, 17.5f, 3.0f, 16.7f)
                verticalLineTo(7.3f)
                curveTo(3.0f, 6.5f, 3.6f, 5.8f, 4.5f, 5.8f)
                close()
            }
            // Floating PiP inner window
            path(fill = stroke) {
                moveTo(12.8f, 11.4f)
                horizontalLineTo(17.8f)
                curveTo(18.3f, 11.4f, 18.7f, 11.8f, 18.7f, 12.3f)
                verticalLineTo(15.2f)
                curveTo(18.7f, 15.7f, 18.3f, 16.1f, 17.8f, 16.1f)
                horizontalLineTo(12.8f)
                curveTo(12.3f, 16.1f, 11.9f, 15.7f, 11.9f, 15.2f)
                verticalLineTo(12.3f)
                curveTo(11.9f, 11.8f, 12.3f, 11.4f, 12.8f, 11.4f)
                close()
            }
        }.build()
    }

    val Rotate: ImageVector by lazy {
        ImageVector.Builder("MirrorRotate", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6.2f, 8.8f)
                horizontalLineTo(15.2f)
                curveTo(16.1f, 8.8f, 16.8f, 9.5f, 16.8f, 10.4f)
                verticalLineTo(18.2f)
                curveTo(16.8f, 19.1f, 16.1f, 19.8f, 15.2f, 19.8f)
                horizontalLineTo(6.2f)
                curveTo(5.3f, 19.8f, 4.6f, 19.1f, 4.6f, 18.2f)
                verticalLineTo(10.4f)
                curveTo(4.6f, 9.5f, 5.3f, 8.8f, 6.2f, 8.8f)
                close()
                // Curved rotation arrow at top-right
                moveTo(14.5f, 4.4f)
                curveTo(17.5f, 4.7f, 19.7f, 7.0f, 19.8f, 10.0f)
                moveTo(14.5f, 4.4f)
                lineTo(16.4f, 2.8f)
                moveTo(14.5f, 4.4f)
                lineTo(16.2f, 6.2f)
            }
        }.build()
    }

    val Fullscreen: ImageVector by lazy {
        ImageVector.Builder("MirrorFullscreen", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4.5f, 9.2f); verticalLineTo(6.2f); curveTo(4.5f, 5.3f, 5.2f, 4.6f, 6.1f, 4.6f); horizontalLineTo(9.1f)
                moveTo(14.9f, 4.6f); horizontalLineTo(17.9f); curveTo(18.8f, 4.6f, 19.5f, 5.3f, 19.5f, 6.2f); verticalLineTo(9.2f)
                moveTo(19.5f, 14.8f); verticalLineTo(17.8f); curveTo(19.5f, 18.7f, 18.8f, 19.4f, 17.9f, 19.4f); horizontalLineTo(14.9f)
                moveTo(9.1f, 19.4f); horizontalLineTo(6.1f); curveTo(5.2f, 19.4f, 4.5f, 18.7f, 4.5f, 17.8f); verticalLineTo(14.8f)
            }
        }.build()
    }

    val PrevTrack: ImageVector by lazy {
        ImageVector.Builder("MirrorPrev", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round) {
                moveTo(6.5f, 6.2f)
                verticalLineTo(17.8f)
            }
            path(fill = stroke) {
                moveTo(17.5f, 6.6f)
                curveTo(17.5f, 5.7f, 16.5f, 5.2f, 15.8f, 5.7f)
                lineTo(9.2f, 10.9f)
                curveTo(8.6f, 11.4f, 8.6f, 12.6f, 9.2f, 13.1f)
                lineTo(15.8f, 18.3f)
                curveTo(16.5f, 18.8f, 17.5f, 18.3f, 17.5f, 17.4f)
                close()
            }
        }.build()
    }

    val NextTrack: ImageVector by lazy {
        ImageVector.Builder("MirrorNext", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round) {
                moveTo(17.5f, 6.2f)
                verticalLineTo(17.8f)
            }
            path(fill = stroke) {
                moveTo(6.5f, 6.6f)
                curveTo(6.5f, 5.7f, 7.5f, 5.2f, 8.2f, 5.7f)
                lineTo(14.8f, 10.9f)
                curveTo(15.4f, 11.4f, 15.4f, 12.6f, 14.8f, 13.1f)
                lineTo(8.2f, 18.3f)
                curveTo(7.5f, 18.8f, 6.5f, 18.3f, 6.5f, 17.4f)
                close()
            }
        }.build()
    }
}
