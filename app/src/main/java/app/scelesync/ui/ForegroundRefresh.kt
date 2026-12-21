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
    check: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestCheck by rememberUpdatedState(check)
    LaunchedEffect(lifecycle, key, enabled) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                latestCheck()
                delay(5_000)
            }
        }
    }
}
