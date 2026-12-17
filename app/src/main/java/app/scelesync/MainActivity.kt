package app.scelesync

import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.scelesync.data.CourseReaderCache
import app.scelesync.data.DashboardCache
import app.scelesync.data.PreviewImageCache
import app.scelesync.data.SceleClient
import app.scelesync.data.ServerCooldownStore
import app.scelesync.data.SessionStore
import app.scelesync.ui.ProvideDeviceTimeZone
import app.scelesync.ui.SceleScreen
import app.scelesync.ui.SceleTheme
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val model = viewModel {
                val diagnostic: ((String) -> Unit)? = if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                    { message -> Log.d("SceleSyncNetwork", message) }
                } else {
                    null
                }
                SceleViewModel(
                    SceleClient(
                        diagnostic = diagnostic,
                        cooldownStore = ServerCooldownStore(File(noBackupFilesDir, "scele-server-cooldown")),
                    ),
                    SessionStore(noBackupFilesDir),
                    DashboardCache(noBackupFilesDir),
                    CourseReaderCache(noBackupFilesDir),
                    PreviewImageCache(noBackupFilesDir),
                )
            }
            val state by model.state.collectAsStateWithLifecycle()
            SceleTheme {
                ProvideDeviceTimeZone {
                    SceleScreen(
                        state = state,
                        onSignIn = model::signIn,
                        onRefresh = model::refresh,
                        onRefreshGrades = model::refreshGrades,
                        onRefreshCourseOutline = model::refreshCourseOutline,
                        onLoadMoreAnnouncements = model::loadMoreAnnouncements,
                        loadPreviewImage = model::loadPreviewImage,
                        savedCourseReading = model::savedCourseReading,
                        fetchCourseReading = model::fetchCourseReading,
                        onRetryRestore = model::retryRestore,
                        onSignOut = model::signOut,
                    )
                }
            }
        }
    }
}
