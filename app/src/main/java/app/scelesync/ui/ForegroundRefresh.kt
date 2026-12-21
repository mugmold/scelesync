package app.scelesync.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun ForegroundRefresh(
    key: Any?,
    enabled: Boolean = true,
    onResumed: () -> Unit = {},
    check: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestCheck by rememberUpdatedState(check)
    val latestOnResumed by rememberUpdatedState(onResumed)
    LaunchedEffect(lifecycle, key, enabled) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            latestOnResumed()
            while (isActive) {
                latestCheck()
                delay(5_000)
            }
        }
    }
}
