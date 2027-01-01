package com.kurogane.dividend.ui.screens

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable

/** Only explicit new tab re-taps are consumed; recreating a saved tab never replays one. */
@Composable
internal fun ConsumeScrollToTopRequest(request: Int, scroll: suspend () -> Unit) {
    var consumed by rememberSaveable { mutableIntStateOf(request) }
    LaunchedEffect(request) {
        val shouldScroll = request > consumed
        consumed = request
        if (shouldScroll) scroll()
    }
}

/** Return a lazy list to its beginning in a fixed 200 ms. */
internal suspend fun LazyListState.scrollToTopIn200ms() {
    val initialIndex = firstVisibleItemIndex
    val initialOffset = firstVisibleItemScrollOffset
    if (initialIndex == 0 && initialOffset == 0) return

    animate(1f, 0f, animationSpec = tween(durationMillis = 200)) { remaining, _ ->
        requestScrollToItem(
            (initialIndex * remaining).roundToInt(),
            if (initialIndex == 0) (initialOffset * remaining).roundToInt() else 0
        )
    }
    scrollToItem(0)
}
