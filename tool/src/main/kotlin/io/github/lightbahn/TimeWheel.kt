package io.github.lightbahn

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Sichtbare Zeilen eines Rädchens; die mittlere ist die gewählte. */
private const val VISIBLE_ROWS = 5

/** So oft wird die Werteliste hintereinander gelegt – wirkt beim Drehen endlos. */
private const val LOOPS = 200

/**
 * Drehrädchen wie im Timer des Light Phone: senkrecht wischen, es rastet auf einem Wert ein.
 * Die Mitte ist hell, die Nachbarn sind abgedunkelt. Ein Tipp auf einen Nachbarn dreht dorthin.
 *
 * @param count    Anzahl der Werte (z. B. 24 Stunden)
 * @param initial  Startwert als Index 0 until [count]
 * @param label    Anzeige für einen Index
 * @param onChange wird mit dem Index des eingerasteten Werts aufgerufen
 */
@Composable
internal fun TimeWheel(
    count: Int,
    initial: Int,
    label: (Int) -> String,
    onChange: (Int) -> Unit,
    width: Dp,
    rowHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val middle = (LOOPS / 2) * count + initial.coerceIn(0, count - 1)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = middle - VISIBLE_ROWS / 2)
    val fling = rememberSnapFlingBehavior(lazyListState = state, snapPosition = SnapPosition.Center)
    val scope = rememberCoroutineScope()

    // Der Eintrag, dessen Mitte der Mitte des Rädchens am nächsten liegt.
    val centered by remember {
        derivedStateOf {
            val info = state.layoutInfo
            val center = (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - center) }?.index
                ?: (state.firstVisibleItemIndex + VISIBLE_ROWS / 2)
        }
    }
    LaunchedEffect(centered) { onChange(centered % count) }

    Box(modifier = modifier.width(width).height(rowHeight * VISIBLE_ROWS)) {
        // Zwei feine Linien markieren die gewählte Zeile.
        val line = LightThemeTokens.colors.contentSecondary
        Box(
            Modifier.align(Alignment.Center).fillMaxWidth().height(rowHeight)
        ) {
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(0.12f.gridUnitsAsDp()).background(line))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(0.12f.gridUnitsAsDp()).background(line))
        }
        LazyColumn(
            state = state,
            flingBehavior = fling,
            modifier = Modifier.fillMaxWidth().height(rowHeight * VISIBLE_ROWS),
        ) {
            items(count * LOOPS) { index ->
                val distance = abs(index - centered)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(rowHeight)
                        .lightClickable {
                            scope.launch { state.animateScrollToItem(index - VISIBLE_ROWS / 2) }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    LightText(
                        text = label(index % count),
                        variant = LightTextVariant.Subtitle,
                        align = TextAlign.Center,
                        lighten = distance != 0,
                        modifier = Modifier.alpha(
                            when (distance) {
                                0 -> 1f
                                1 -> 0.55f
                                else -> 0.25f
                            },
                        ),
                    )
                }
            }
        }
    }
}
