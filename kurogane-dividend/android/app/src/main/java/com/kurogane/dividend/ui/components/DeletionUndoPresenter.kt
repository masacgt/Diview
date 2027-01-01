package com.kurogane.dividend.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.kurogane.dividend.viewmodel.DeletedPortfolioItem
import com.kurogane.dividend.viewmodel.DividendViewModel
import kotlinx.coroutines.withTimeoutOrNull

/** Install once above production NavHost. Standalone feature screens use the same presenter for tests/previews. */
@Composable
fun DeletionUndoPresenter(viewModel: DividendViewModel, host: SnackbarHostState) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(viewModel, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) viewModel.expireDeletionUndo()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val entries by viewModel.pendingDeletionUndo.collectAsStateWithLifecycle()
    val entry = entries.firstOrNull()
    LaunchedEffect(entry?.token, host) {
        val current = entry ?: return@LaunchedEffect
        val timeLeft = viewModel.deletionUndoRemainingMillis(current.token)
        if (timeLeft <= 0L) {
            viewModel.dismissDeletionUndo(current.token)
            return@LaunchedEffect
        }
        val item = current.item
        val name = viewModel.japaneseDisplayName(item.code, item.name)
        val message = when (item) {
            is DeletedPortfolioItem.Held -> "${name}を保有銘柄から削除しました"
            is DeletedPortfolioItem.Watched -> "${name}をWatchlistから削除しました"
        }
        // Navigation does not own this coroutine. Timeout also bounds time spent queued behind another message.
        val result = withTimeoutOrNull(timeLeft) {
            host.showDiviewSnackbar(message, actionLabel = "元に戻す", withDismissAction = true,
                duration = SnackbarDuration.Short, tone = DiviewSnackbarTone.Success)
        }
        if (result == SnackbarResult.ActionPerformed) viewModel.undoDeletion(current.token)
        else viewModel.dismissDeletionUndo(current.token)
    }
}
