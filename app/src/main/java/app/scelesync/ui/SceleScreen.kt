package app.scelesync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.SubmissionTarget
import app.scelesync.updates.InboxEntry
import app.scelesync.updates.UpdateDestination

@Composable
internal fun SceleScreen(
    state: SceleUiState,
    onSignIn: (String, String) -> Unit,
    onRefresh: (Boolean) -> Unit,
    onRefreshDeadlines: (Boolean) -> Unit,
    onRefreshGrades: (Long?, Boolean) -> Unit,
    onRefreshCourseOutline: (Long, Boolean) -> Unit,
    onRefreshSearchIndex: () -> Unit,
    onLoadMoreAnnouncements: () -> Unit,
    loadPreviewImage: PreviewImageLoader,
    savedCourseReading: SavedCourseReadingLoader,
    fetchCourseReading: CourseReadingLoader,
    onRetryRestore: (Boolean) -> Unit,
    onSignOut: () -> Unit,
    onOpenSettings: () -> Unit,
    updateDestination: UpdateDestination?,
    onUpdateOpened: () -> Unit,
    inbox: List<InboxEntry>,
    onReadInbox: (Set<String>) -> Unit,
    onMarkInboxEntryRead: (String) -> Unit,
    onRefreshSubmission: (SubmissionTarget, String?) -> Unit,
    mutedCourseIds: Set<Long>,
    notificationsActive: Boolean,
    showGradeValues: Boolean,
    hideSubmittedDeadlines: Boolean,
    onMuteCourse: (Long, Boolean) -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            when (state) {
                is SceleUiState.Restoring -> {
                    ForegroundRefresh(state.error, enabled = state.error != null) { onRetryRestore(false) }
                    RestoreScreen(state.error, { onRetryRestore(true) }, onSignOut)
                }
                is SceleUiState.SignedOut -> SignInScreen(state, onSignIn)
                is SceleUiState.SignedIn -> SignedInScreen(
                    state = state,
                    onRefresh = onRefresh,
                    onRefreshDeadlines = onRefreshDeadlines,
                    onRefreshGrades = onRefreshGrades,
                    onRefreshCourseOutline = onRefreshCourseOutline,
                    onRefreshSearchIndex = onRefreshSearchIndex,
                    onLoadMoreAnnouncements = onLoadMoreAnnouncements,
                    loadPreviewImage = loadPreviewImage,
                    savedCourseReading = savedCourseReading,
                    fetchCourseReading = fetchCourseReading,
                    onSignOut = onSignOut,
                    onOpenSettings = onOpenSettings,
                    updateDestination = updateDestination,
                    onUpdateOpened = onUpdateOpened,
                    inbox = inbox,
                    onReadInbox = onReadInbox,
                    onMarkInboxEntryRead = onMarkInboxEntryRead,
                    onRefreshSubmission = onRefreshSubmission,
                    mutedCourseIds = mutedCourseIds,
                    notificationsActive = notificationsActive,
                    showGradeValues = showGradeValues,
                    hideSubmittedDeadlines = hideSubmittedDeadlines,
                    onMuteCourse = onMuteCourse,
                )
            }
        }
    }
}

@Composable
private fun RestoreScreen(error: Int?, onRetry: () -> Unit, onSignOut: () -> Unit) {
    if (error == null) {
        CenteredLoadingStatus(R.string.restoring, Modifier.fillMaxSize())
        return
    }
    Column(
        modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(error), color = MaterialTheme.colorScheme.error)
        Button(onClick = onRetry) { Text(stringResource(R.string.retry)) }
        TextButton(onClick = onSignOut) { Text(stringResource(R.string.sign_out)) }
    }
}

@Composable
private fun SignInScreen(state: SceleUiState.SignedOut, onSignIn: (String, String) -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val canSubmit = !state.busy && username.isNotBlank() && password.isNotEmpty()
    val submit = {
        if (canSubmit) {
            focus.clearFocus()
            onSignIn(username, password)
            password = ""
        }
    }

    Column(
        modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FeaturePanel(Modifier.fillMaxWidth()) {
            SceleBrandMark(Modifier.size(56.dp))
            ScreenHeading(stringResource(R.string.app_name), subtitle = stringResource(R.string.sign_in_hint))
        }
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text(stringResource(R.string.username)) },
            enabled = !state.busy,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Next,
            ),
            keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(stringResource(R.string.password)) },
            visualTransformation = PasswordVisualTransformation(),
            enabled = !state.busy,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth(),
        )
        state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        Button(onClick = submit, enabled = canSubmit, modifier = Modifier.fillMaxWidth()) {
            if (state.busy) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LoadingRing(Modifier.size(17.dp))
                    Text(stringResource(R.string.signing_in))
                }
            } else {
                Text(stringResource(R.string.sign_in))
            }
        }
    }
}
