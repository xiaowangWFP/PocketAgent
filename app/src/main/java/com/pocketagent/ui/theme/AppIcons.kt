package com.pocketagent.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Handcrafted lightweight vector icons matching `design/ui-preview.html`
 * to avoid pulling `material-icons-extended` (+3~8 MB).
 */
object AppIcons {

    val MenuLines: ImageVector by lazy {
        strokeIcon("MenuLines", width = 1.85f) {
            moveTo(4f, 7f); horizontalLineTo(20f)
            moveTo(4f, 12f); horizontalLineTo(15f)
            moveTo(4f, 17f); horizontalLineTo(20f)
        }
    }

    val Compose: ImageVector by lazy {
        strokeIcon("Compose", width = 1.75f) {
            moveTo(12f, 3f)
            horizontalLineTo(5f)
            curveTo(3.9f, 3f, 3f, 3.9f, 3f, 5f)
            verticalLineTo(19f)
            curveTo(3f, 20.1f, 3.9f, 21f, 5f, 21f)
            horizontalLineTo(19f)
            curveTo(20.1f, 21f, 21f, 20.1f, 21f, 19f)
            verticalLineTo(12f)
            moveTo(18.4f, 2.6f)
            curveTo(19.2f, 1.8f, 20.6f, 1.8f, 21.4f, 2.6f)
            curveTo(22.2f, 3.4f, 22.2f, 4.8f, 21.4f, 5.6f)
            lineTo(12f, 15f)
            lineTo(8f, 16f)
            lineTo(9f, 12f)
            close()
        }
    }

    val ArrowUp: ImageVector by lazy {
        strokeIcon("ArrowUp", width = 2.3f) {
            moveTo(12f, 19f); verticalLineTo(5f)
            moveTo(6f, 11f); lineTo(12f, 5f); lineTo(18f, 11f)
        }
    }

    val Sliders: ImageVector by lazy {
        strokeIcon("Sliders", width = 1.9f) {
            moveTo(4f, 21f); verticalLineTo(14f)
            moveTo(4f, 10f); verticalLineTo(3f)
            moveTo(12f, 21f); verticalLineTo(12f)
            moveTo(12f, 8f); verticalLineTo(3f)
            moveTo(20f, 21f); verticalLineTo(16f)
            moveTo(20f, 12f); verticalLineTo(3f)
            moveTo(1f, 14f); horizontalLineTo(7f)
            moveTo(9f, 8f); horizontalLineTo(15f)
            moveTo(17f, 16f); horizontalLineTo(23f)
        }
    }

    val Wrench: ImageVector by lazy {
        strokeIcon("Wrench", width = 1.9f) {
            moveTo(14.7f, 6.3f)
            curveTo(14.3f, 6.7f, 14.3f, 7.3f, 14.7f, 7.7f)
            lineTo(16.3f, 9.3f)
            curveTo(16.7f, 9.7f, 17.3f, 9.7f, 17.7f, 9.3f)
            lineTo(21.4f, 5.6f)
            curveTo(22.6f, 8.2f, 21.8f, 11.4f, 19.6f, 13.4f)
            curveTo(17.7f, 15.1f, 14.9f, 15.4f, 12.6f, 14.2f)
            lineTo(5.7f, 21.1f)
            curveTo(4.9f, 21.9f, 3.6f, 21.9f, 2.8f, 21.1f)
            curveTo(2.0f, 20.3f, 2.0f, 19.0f, 2.8f, 18.2f)
            lineTo(9.7f, 11.3f)
            curveTo(8.5f, 9.0f, 8.8f, 6.2f, 10.5f, 4.3f)
            curveTo(12.5f, 2.1f, 15.7f, 1.3f, 18.3f, 2.5f)
            close()
        }
    }

    val FolderDownload: ImageVector by lazy {
        strokeIcon("FolderDownload", width = 1.8f) {
            moveTo(3f, 7f)
            curveTo(3f, 5.9f, 3.9f, 5f, 5f, 5f)
            horizontalLineTo(9f)
            lineTo(11f, 7f)
            horizontalLineTo(19f)
            curveTo(20.1f, 7f, 21f, 7.9f, 21f, 9f)
            verticalLineTo(17f)
            curveTo(21f, 18.1f, 20.1f, 19f, 19f, 19f)
            horizontalLineTo(5f)
            curveTo(3.9f, 19f, 3f, 18.1f, 3f, 17f)
            close()
            moveTo(12f, 11f); verticalLineTo(16f)
            moveTo(9.5f, 13.5f); lineTo(12f, 16f); lineTo(14.5f, 13.5f)
        }
    }

    val Search: ImageVector by lazy {
        strokeIcon("Search", width = 1.85f) {
            moveTo(18f, 11f)
            arcTo(7f, 7f, 0f, true, true, 4f, 11f)
            arcTo(7f, 7f, 0f, true, true, 18f, 11f)
            moveTo(20f, 20f); lineTo(16.5f, 16.5f)
        }
    }

    val AlarmClock: ImageVector by lazy {
        strokeIcon("AlarmClock", width = 1.8f) {
            moveTo(20f, 13f)
            arcTo(8f, 8f, 0f, true, true, 4f, 13f)
            arcTo(8f, 8f, 0f, true, true, 20f, 13f)
            moveTo(12f, 9f); verticalLineTo(13f); lineTo(14.5f, 14.5f)
            moveTo(5f, 3f); lineTo(2f, 6f)
            moveTo(22f, 6f); lineTo(19f, 3f)
        }
    }

    val Document: ImageVector by lazy {
        strokeIcon("Document", width = 1.8f) {
            moveTo(14f, 2f)
            horizontalLineTo(6f)
            curveTo(4.9f, 2f, 4f, 2.9f, 4f, 4f)
            verticalLineTo(20f)
            curveTo(4f, 21.1f, 4.9f, 22f, 6f, 22f)
            horizontalLineTo(18f)
            curveTo(19.1f, 22f, 20f, 21.1f, 20f, 20f)
            verticalLineTo(8f)
            close()
            moveTo(14f, 2f); verticalLineTo(8f); horizontalLineTo(20f)
            moveTo(8f, 13f); horizontalLineTo(16f)
            moveTo(8f, 17f); horizontalLineTo(13f)
        }
    }

    val Book: ImageVector by lazy {
        strokeIcon("Book", width = 1.8f) {
            moveTo(4f, 19.5f)
            curveTo(4f, 18.1f, 5.1f, 17f, 6.5f, 17f)
            horizontalLineTo(20f)
            moveTo(6.5f, 2f)
            horizontalLineTo(20f)
            verticalLineTo(22f)
            horizontalLineTo(6.5f)
            curveTo(5.1f, 22f, 4f, 20.9f, 4f, 19.5f)
            verticalLineTo(4.5f)
            curveTo(4f, 3.1f, 5.1f, 2f, 6.5f, 2f)
            close()
        }
    }

    val SettingsGear: ImageVector by lazy {
        strokeIcon("SettingsGear", width = 1.8f) {
            moveTo(15f, 12f)
            arcTo(3f, 3f, 0f, true, true, 9f, 12f)
            arcTo(3f, 3f, 0f, true, true, 15f, 12f)
            moveTo(12f, 2f); verticalLineTo(4.2f)
            moveTo(12f, 19.8f); verticalLineTo(22f)
            moveTo(4.9f, 4.9f); lineTo(6.5f, 6.5f)
            moveTo(17.5f, 17.5f); lineTo(19.1f, 19.1f)
            moveTo(2f, 12f); horizontalLineTo(4.2f)
            moveTo(19.8f, 12f); horizontalLineTo(22f)
            moveTo(4.9f, 19.1f); lineTo(6.5f, 17.5f)
            moveTo(17.5f, 6.5f); lineTo(19.1f, 4.9f)
            moveTo(19.6f, 12f)
            arcTo(7.6f, 7.6f, 0f, true, true, 4.4f, 12f)
            arcTo(7.6f, 7.6f, 0f, true, true, 19.6f, 12f)
        }
    }

    val Shield: ImageVector by lazy {
        strokeIcon("Shield", width = 1.85f) {
            moveTo(12f, 22f)
            curveTo(12f, 22f, 20f, 18f, 20f, 12f)
            verticalLineTo(5f)
            lineTo(12f, 2f)
            lineTo(4f, 5f)
            verticalLineTo(12f)
            curveTo(4f, 18f, 12f, 22f, 12f, 22f)
            close()
        }
    }

    val Lock: ImageVector by lazy {
        strokeIcon("Lock", width = 1.8f) {
            moveTo(5f, 11f)
            horizontalLineTo(19f)
            curveTo(20.1f, 11f, 21f, 11.9f, 21f, 13f)
            verticalLineTo(19f)
            curveTo(21f, 20.1f, 20.1f, 21f, 19f, 21f)
            horizontalLineTo(5f)
            curveTo(3.9f, 21f, 3f, 20.1f, 3f, 19f)
            verticalLineTo(13f)
            curveTo(3f, 11.9f, 3.9f, 11f, 5f, 11f)
            close()
            moveTo(7f, 11f)
            verticalLineTo(7f)
            arcTo(5f, 5f, 0f, false, true, 17f, 7f)
            verticalLineTo(11f)
        }
    }

    val Phone: ImageVector by lazy {
        strokeIcon("Phone", width = 1.8f) {
            moveTo(8.5f, 2f)
            horizontalLineTo(15.5f)
            curveTo(16.9f, 2f, 18f, 3.1f, 18f, 4.5f)
            verticalLineTo(19.5f)
            curveTo(18f, 20.9f, 16.9f, 22f, 15.5f, 22f)
            horizontalLineTo(8.5f)
            curveTo(7.1f, 22f, 6f, 20.9f, 6f, 19.5f)
            verticalLineTo(4.5f)
            curveTo(6f, 3.1f, 7.1f, 2f, 8.5f, 2f)
            close()
            moveTo(11.5f, 18f); horizontalLineTo(12.5f)
        }
    }

    val Calendar: ImageVector by lazy {
        strokeIcon("Calendar", width = 1.8f) {
            moveTo(5f, 4f)
            horizontalLineTo(19f)
            curveTo(20.1f, 4f, 21f, 4.9f, 21f, 6f)
            verticalLineTo(20f)
            curveTo(21f, 21.1f, 20.1f, 22f, 19f, 22f)
            horizontalLineTo(5f)
            curveTo(3.9f, 22f, 3f, 21.1f, 3f, 20f)
            verticalLineTo(6f)
            curveTo(3f, 4.9f, 3.9f, 4f, 5f, 4f)
            close()
            moveTo(16f, 2f); verticalLineTo(6f)
            moveTo(8f, 2f); verticalLineTo(6f)
            moveTo(3f, 10f); horizontalLineTo(21f)
        }
    }

    val Overlay: ImageVector by lazy {
        strokeIcon("Overlay", width = 1.8f) {
            moveTo(6f, 3f)
            horizontalLineTo(18f)
            curveTo(19.7f, 3f, 21f, 4.3f, 21f, 6f)
            verticalLineTo(18f)
            curveTo(21f, 19.7f, 19.7f, 21f, 18f, 21f)
            horizontalLineTo(6f)
            curveTo(4.3f, 21f, 3f, 19.7f, 3f, 18f)
            verticalLineTo(6f)
            curveTo(3f, 4.3f, 4.3f, 3f, 6f, 3f)
            close()
            moveTo(12.5f, 11f)
            horizontalLineTo(16.5f)
            curveTo(17.3f, 11f, 18f, 11.7f, 18f, 12.5f)
            verticalLineTo(16.5f)
            curveTo(18f, 17.3f, 17.3f, 18f, 16.5f, 18f)
            horizontalLineTo(12.5f)
            curveTo(11.7f, 18f, 11f, 17.3f, 11f, 16.5f)
            verticalLineTo(12.5f)
            curveTo(11f, 11.7f, 11.7f, 11f, 12.5f, 11f)
            close()
        }
    }

    val Info: ImageVector by lazy {
        strokeIcon("Info", width = 1.8f) {
            moveTo(21f, 12f)
            arcTo(9f, 9f, 0f, true, true, 3f, 12f)
            arcTo(9f, 9f, 0f, true, true, 21f, 12f)
            moveTo(12f, 16f); verticalLineTo(12f)
            moveTo(12f, 8f); horizontalLineTo(12.02f)
        }
    }

    val Retry: ImageVector by lazy {
        strokeIcon("Retry", width = 1.85f) {
            moveTo(3f, 12f)
            arcTo(9f, 9f, 0f, true, false, 6f, 5.3f)
            lineTo(3f, 8f)
            moveTo(3f, 3f); verticalLineTo(8f); horizontalLineTo(8f)
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight", width = 2f) {
            moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f)
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokeIcon("ChevronDown", width = 2f) {
            moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f)
        }
    }

    val Back: ImageVector by lazy {
        strokeIcon("Back", width = 1.9f) {
            moveTo(15f, 18f); lineTo(9f, 12f); lineTo(15f, 6f)
        }
    }

    val Plus: ImageVector by lazy {
        strokeIcon("Plus", width = 2.1f) {
            moveTo(12f, 5f); verticalLineTo(19f)
            moveTo(5f, 12f); horizontalLineTo(19f)
        }
    }

    val Check: ImageVector by lazy {
        strokeIcon("Check", width = 2.5f) {
            moveTo(5f, 12f); lineTo(10f, 17f); lineTo(20f, 7f)
        }
    }

    val Chat: ImageVector by lazy {
        icon("Chat") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(4f, 4f)
                horizontalLineTo(20f)
                curveTo(21.1f, 4f, 22f, 4.9f, 22f, 6f)
                verticalLineTo(16f)
                curveTo(22f, 17.1f, 21.1f, 18f, 20f, 18f)
                horizontalLineTo(7f)
                lineTo(3f, 21.5f)
                verticalLineTo(6f)
                curveTo(3f, 4.9f, 3.9f, 4f, 4f, 4f)
                close()
            }
        }
    }

    val History: ImageVector by lazy {
        strokeIcon("History", width = 1.85f) {
            moveTo(3f, 12f)
            arcTo(9f, 9f, 0f, true, true, 6f, 18.7f)
            moveTo(3f, 12f); verticalLineTo(7f)
            moveTo(3f, 12f); horizontalLineTo(8f)
            moveTo(12f, 7f); verticalLineTo(12f); lineTo(15.5f, 14f)
        }
    }

    val Undo: ImageVector by lazy {
        strokeIcon("Undo", width = 1.9f) {
            moveTo(9f, 14f); lineTo(4f, 9f); lineTo(9f, 4f)
            moveTo(20f, 20f); verticalLineTo(13f)
            arcTo(4f, 4f, 0f, false, false, 16f, 9f)
            horizontalLineTo(4f)
        }
    }

    val Stop: ImageVector by lazy {
        icon("Stop") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(7f, 7f)
                horizontalLineTo(17f)
                verticalLineTo(17f)
                horizontalLineTo(7f)
                close()
            }
        }
    }

    val Attach: ImageVector by lazy {
        strokeIcon("Attach", width = 1.9f) {
            moveTo(21f, 11.5f)
            lineTo(12.2f, 20.3f)
            arcTo(5f, 5f, 0f, false, true, 5.1f, 13.2f)
            lineTo(14.5f, 3.8f)
            arcTo(3.2f, 3.2f, 0f, false, true, 19f, 8.3f)
            lineTo(9.6f, 17.7f)
            arcTo(1.5f, 1.5f, 0f, false, true, 7.5f, 15.6f)
            lineTo(16f, 7.1f)
        }
    }

    val Folder: ImageVector by lazy {
        strokeIcon("Folder", width = 1.8f) {
            moveTo(3f, 7f)
            curveTo(3f, 5.9f, 3.9f, 5f, 5f, 5f)
            horizontalLineTo(9f)
            lineTo(11f, 7f)
            horizontalLineTo(19f)
            curveTo(20.1f, 7f, 21f, 7.9f, 21f, 9f)
            verticalLineTo(17f)
            curveTo(21f, 18.1f, 20.1f, 19f, 19f, 19f)
            horizontalLineTo(5f)
            curveTo(3.9f, 19f, 3f, 18.1f, 3f, 17f)
            close()
        }
    }

    val Sparkle: ImageVector by lazy {
        strokeIcon("Sparkle", width = 1.85f) {
            moveTo(12f, 3f)
            lineTo(10.1f, 8.8f)
            curveTo(9.7f, 9.5f, 9.2f, 10.0f, 8.5f, 10.3f)
            lineTo(3f, 12f)
            lineTo(8.8f, 13.9f)
            curveTo(9.5f, 14.3f, 10.0f, 14.8f, 10.3f, 15.5f)
            lineTo(12f, 21f)
            lineTo(13.9f, 15.2f)
            curveTo(14.3f, 14.5f, 14.8f, 14.0f, 15.5f, 13.7f)
            lineTo(21f, 12f)
            lineTo(15.2f, 10.1f)
            curveTo(14.5f, 9.7f, 14.0f, 9.2f, 13.7f, 8.5f)
            close()
        }
    }

    val Mic: ImageVector by lazy {
        strokeIcon("Mic", width = 1.8f) {
            moveTo(12f, 2f)
            curveTo(10.34f, 2f, 9f, 3.34f, 9f, 5f)
            verticalLineTo(11f)
            curveTo(9f, 12.66f, 10.34f, 14f, 12f, 14f)
            curveTo(13.66f, 14f, 15f, 12.66f, 15f, 11f)
            verticalLineTo(5f)
            curveTo(15f, 3.34f, 13.66f, 2f, 12f, 2f)
            close()
            moveTo(5f, 10f)
            arcTo(7f, 7f, 0f, false, false, 19f, 10f)
            moveTo(12f, 17f); verticalLineTo(21f)
            moveTo(9f, 21f); horizontalLineTo(15f)
        }
    }

    val Copy: ImageVector by lazy {
        strokeIcon("Copy", width = 1.85f) {
            moveTo(11f, 9f)
            horizontalLineTo(20f)
            curveTo(21.1f, 9f, 22f, 9.9f, 22f, 11f)
            verticalLineTo(20f)
            curveTo(22f, 21.1f, 21.1f, 22f, 20f, 22f)
            horizontalLineTo(11f)
            curveTo(9.9f, 22f, 9f, 21.1f, 9f, 20f)
            verticalLineTo(11f)
            curveTo(9f, 9.9f, 9.9f, 9f, 11f, 9f)
            close()
            moveTo(5f, 15f)
            horizontalLineTo(4f)
            curveTo(2.9f, 15f, 2f, 14.1f, 2f, 13f)
            verticalLineTo(4f)
            curveTo(2f, 2.9f, 2.9f, 2f, 4f, 2f)
            horizontalLineTo(13f)
            curveTo(14.1f, 2f, 15f, 2.9f, 15f, 4f)
            verticalLineTo(5f)
        }
    }

    val OpenExternal: ImageVector by lazy {
        strokeIcon("OpenExternal", width = 1.85f) {
            moveTo(14f, 4f); horizontalLineTo(20f); verticalLineTo(10f)
            moveTo(10f, 14f); lineTo(20f, 4f)
            moveTo(19f, 14f); verticalLineTo(19f); horizontalLineTo(5f); verticalLineTo(5f); horizontalLineTo(10f)
        }
    }

    val Globe: ImageVector by lazy {
        strokeIcon("Globe", width = 1.8f) {
            moveTo(21f, 12f)
            arcTo(9f, 9f, 0f, true, true, 3f, 12f)
            arcTo(9f, 9f, 0f, true, true, 21f, 12f)
            moveTo(3.5f, 9f); horizontalLineTo(20.5f)
            moveTo(3.5f, 15f); horizontalLineTo(20.5f)
            moveTo(12f, 3f)
            curveTo(14.8f, 6.2f, 14.8f, 17.8f, 12f, 21f)
            moveTo(12f, 3f)
            curveTo(9.2f, 6.2f, 9.2f, 17.8f, 12f, 21f)
        }
    }

    val Volume: ImageVector by lazy {
        strokeIcon("Volume", width = 1.85f) {
            moveTo(11f, 5f)
            lineTo(6f, 9f)
            horizontalLineTo(3f)
            verticalLineTo(15f)
            horizontalLineTo(6f)
            lineTo(11f, 19f)
            close()
            moveTo(15.5f, 8.5f)
            curveTo(17.2f, 10.2f, 17.2f, 13.8f, 15.5f, 15.5f)
            moveTo(18.5f, 6f)
            curveTo(21.4f, 8.9f, 21.4f, 15.1f, 18.5f, 18f)
        }
    }

    private fun strokeIcon(
        name: String,
        width: Float,
        block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit
    ): ImageVector = icon(name) {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block
        )
    }

    private fun icon(
        name: String,
        block: ImageVector.Builder.() -> Unit
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply(block).build()
}
