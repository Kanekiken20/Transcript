package com.livebilingual.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Lightweight vector icons avoiding the 40 MB material-icons-extended artifact.
 * Keeps APK tiny and builds fast.
 */
object AppIcons {
    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()
    }

    val Mic: ImageVector by lazy {
        icon("Mic") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 2f)
                arcTo(3f, 3f, 0f, false, false, 9f, 5f)
                verticalLineTo(12f)
                arcTo(3f, 3f, 0f, false, false, 15f, 12f)
                verticalLineTo(5f)
                arcTo(3f, 3f, 0f, false, false, 12f, 2f)
                close()
                moveTo(19f, 10f)
                verticalLineTo(12f)
                arcTo(7f, 7f, 0f, false, true, 5f, 12f)
                verticalLineTo(10f)
                moveTo(12f, 19f)
                verticalLineTo(22f)
            }
        }
    }

    val Speaker: ImageVector by lazy {
        icon("Speaker") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(11f, 5f)
                lineTo(6f, 9f)
                horizontalLineTo(2f)
                verticalLineTo(15f)
                horizontalLineTo(6f)
                lineTo(11f, 19f)
                close()
                moveTo(15.54f, 8.46f)
                arcTo(5f, 5f, 0f, false, true, 15.54f, 15.54f)
                moveTo(19.07f, 4.93f)
                arcTo(10f, 10f, 0f, false, true, 19.07f, 19.07f)
            }
        }
    }

    val Stop: ImageVector by lazy {
        icon("Stop") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 6f)
                horizontalLineTo(18f)
                verticalLineTo(18f)
                horizontalLineTo(6f)
                close()
            }
        }
    }

    val Captions: ImageVector by lazy {
        icon("Captions") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3f, 5f)
                horizontalLineTo(21f)
                verticalLineTo(19f)
                horizontalLineTo(3f)
                close()
                moveTo(7f, 11f)
                horizontalLineTo(13f)
                moveTo(7f, 15f)
                horizontalLineTo(17f)
            }
        }
    }

    val History: ImageVector by lazy {
        icon("History") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3f, 12f)
                arcTo(9f, 9f, 0f, true, false, 6f, 5.3f)
                moveTo(3f, 3f)
                verticalLineTo(8f)
                horizontalLineTo(8f)
                moveTo(12f, 7f)
                verticalLineTo(12f)
                lineTo(15f, 14f)
            }
        }
    }

    val Unlock: ImageVector by lazy {
        icon("Unlock") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(5f, 11f)
                horizontalLineTo(19f)
                verticalLineTo(21f)
                horizontalLineTo(5f)
                close()
                moveTo(7f, 11f)
                verticalLineTo(7f)
                arcTo(5f, 5f, 0f, false, true, 16.9f, 6f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        icon("Copy") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9f, 9f)
                horizontalLineTo(20f)
                verticalLineTo(20f)
                horizontalLineTo(9f)
                close()
                moveTo(5f, 15f)
                horizontalLineTo(4f)
                verticalLineTo(4f)
                horizontalLineTo(15f)
                verticalLineTo(5f)
            }
        }
    }

    val Download: ImageVector by lazy {
        icon("Download") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 3f)
                verticalLineTo(15f)
                moveTo(7f, 10f)
                lineTo(12f, 15f)
                lineTo(17f, 10f)
                moveTo(4f, 20f)
                horizontalLineTo(20f)
            }
        }
    }

    val Sparkle: ImageVector by lazy {
        icon("Sparkle") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 3f)
                lineTo(14.5f, 9.5f)
                lineTo(21f, 12f)
                lineTo(14.5f, 14.5f)
                lineTo(12f, 21f)
                lineTo(9.5f, 14.5f)
                lineTo(3f, 12f)
                lineTo(9.5f, 9.5f)
                close()
            }
        }
    }
}
