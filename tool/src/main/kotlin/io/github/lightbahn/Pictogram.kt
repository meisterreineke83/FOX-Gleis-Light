package io.github.lightbahn

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp

private const val VIEWPORT = 48f

/** Linienzeichnungen (48 × 48) für Knöpfe, zu denen das SDK kein Symbol hat. */
internal enum class Pictogram(val pathData: String) {
    /** Fahrkarte mit Zug und Abrisskante. */
    TICKET(
        "M4 12H44V19.5A4.5 4.5 0 0 0 44 28.5V36H4V28.5A4.5 4.5 0 0 0 4 19.5Z M34 16V18 M34 23V25 M34 30V32 " +
            "M15 16.5H23A2.5 2.5 0 0 1 25.5 19V26.5A2.5 2.5 0 0 1 23 29H15A2.5 2.5 0 0 1 12.5 26.5V19A2.5 2.5 0 0 1 15 16.5Z " +
            "M12.5 23H25.5 M15.5 29L13.5 32 M22.5 29L24.5 32"
    ),
}

@Composable
internal fun PictogramView(pictogram: Pictogram, sizeUnits: Float, modifier: Modifier = Modifier) {
    val path = remember(pictogram) { PathParser().parsePathString(pictogram.pathData).toPath() }
    val color = LightThemeTokens.colors.content
    Canvas(modifier.size(sizeUnits.gridUnitsAsDp())) {
        scale(size.minDimension / VIEWPORT, pivot = Offset.Zero) {
            drawPath(path, color, style = Stroke(width = 2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
