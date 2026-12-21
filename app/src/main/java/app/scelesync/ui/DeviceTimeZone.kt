package app.scelesync.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import android.text.format.DateFormat
import app.scelesync.R
import app.scelesync.data.displayCalendarDate
import app.scelesync.data.displayClock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

internal val LocalTimeZone = staticCompositionLocalOf { ZoneId.systemDefault() }
internal val LocalDisplayNow = compositionLocalOf { Instant.now() }

@Composable
internal fun ProvideDeviceTimeZone(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    var zone by remember { mutableStateOf(ZoneId.systemDefault()) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                zone = ZoneId.systemDefault()
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(Intent.ACTION_TIMEZONE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        zone = ZoneId.systemDefault()
        onDispose { context.unregisterReceiver(receiver) }
    }
    CompositionLocalProvider(LocalTimeZone provides zone, LocalDisplayNow provides rememberCurrentTime(), content = content)
}

@Composable
internal fun localClock(time: LocalTime): String = time.displayClock(DateFormat.is24HourFormat(LocalContext.current))

@Composable
internal fun localDeadline(instant: Instant?): String {
    if (instant == null) return stringResource(R.string.no_due)
    val clock = localClock(instant.atZone(LocalTimeZone.current).toLocalTime())
    return stringResource(R.string.due_at, localDayLabel(instant), clock)
}

@Composable
internal fun localDayLabel(instant: Instant): String {
    val zone = LocalTimeZone.current
    val today = LocalDisplayNow.current.atZone(zone).toLocalDate()
    return when (val day = instant.atZone(zone).toLocalDate()) {
        today -> stringResource(R.string.range_today)
        today.plusDays(1) -> stringResource(R.string.local_tomorrow)
        today.minusDays(1) -> stringResource(R.string.local_yesterday)
        else -> day.displayCalendarDate(today)
    }
}
