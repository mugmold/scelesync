package app.scelesync

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import app.scelesync.calendar.DeadlineCalendar
import app.scelesync.calendar.enqueueCalendarSync
import app.scelesync.data.CourseContentRepository
import app.scelesync.data.CourseReaderCache
import app.scelesync.data.DashboardCache
import app.scelesync.data.DashboardRepository
import app.scelesync.data.PreviewImageCache
import app.scelesync.data.SceleClient
import app.scelesync.data.SceleSessionRepository
import app.scelesync.data.ServerCooldownStore
import app.scelesync.data.SessionStore
import app.scelesync.updates.BackgroundUpdates
import app.scelesync.widget.refreshDeadlineWidgets
import java.io.File

class SceleApplication : Application() {
    internal val client by lazy {
        val diagnostic: ((String) -> Unit)? = if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            { message -> Log.d("SceleSyncNetwork", message) }
        } else {
            null
        }
        SceleClient(
            diagnostic = diagnostic,
            cooldownStore = ServerCooldownStore(File(noBackupFilesDir, "scele-server-cooldown")),
        )
    }
    internal val sessions by lazy { SessionStore(noBackupFilesDir) { refreshDeadlineWidgets(this) } }
    internal val deadlineCalendar by lazy { DeadlineCalendar(this) }
    internal val dashboardCache by lazy {
        DashboardCache(noBackupFilesDir) { account ->
            refreshDeadlineWidgets(this)
            enqueueCalendarSync(this, account)
        }
    }
    internal val dashboard by lazy { DashboardRepository(client, dashboardCache) }
    internal val readerCache by lazy { CourseReaderCache(noBackupFilesDir) }
    internal val courseContent by lazy { CourseContentRepository(client, readerCache, PreviewImageCache(noBackupFilesDir)) }
    internal val sessionRepository by lazy { SceleSessionRepository(client, sessions, dashboard, courseContent) }
    internal val updates by lazy { BackgroundUpdates(this) }
}
