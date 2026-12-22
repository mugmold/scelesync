package app.scelesync.ui

import androidx.compose.runtime.Composable
import app.scelesync.data.ActivityGrade
import app.scelesync.data.Assignment
import app.scelesync.data.Course
import app.scelesync.data.CourseActivity
import app.scelesync.data.Deadline
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.futureOpening
import java.time.Instant

@Composable
internal fun DashboardActivityDetail(
    course: Course,
    activity: CourseActivity,
    assignment: Assignment?,
    dueAt: Instant?,
    submission: SubmissionCheck?,
    extensionDue: Instant?,
    submissionFailed: Boolean,
    discussionId: Long?,
    discussionSubject: String,
    now: Instant,
    loadPreviewImage: PreviewImageLoader,
    savedCourseReading: SavedCourseReadingLoader,
    fetchCourseReading: CourseReadingLoader,
    onBack: () -> Unit,
    notice: (@Composable () -> Unit)?,
    grades: List<ActivityGrade>,
) {
    val submissionUnavailable = submissionFailed || submission?.verified == false

    when {
        activity.type == "forum" -> CourseForumScreen(
            course, activity, loadPreviewImage, savedCourseReading, fetchCourseReading, onBack,
            initialDiscussionId = discussionId,
            initialDiscussionSubject = discussionSubject,
            grades = grades,
        )
        activity.type == "page" -> CoursePageScreen(
            course, activity, loadPreviewImage, savedCourseReading, fetchCourseReading, onBack, grades,
        )
        (activity.type == "assign" || activity.type == "quiz") && assignment != null -> {
            val preview = if (assignment.opensAt.futureOpening(now) != null) assignment else assignment.copy(
                instructionsHtml = assignment.instructionsHtml.ifBlank { activity.description },
                attachments = (assignment.attachments + activity.files).distinctBy { it.url ?: it.name },
            )
            AssignmentDetail(
                preview, loadPreviewImage, onBack, submission, showOpeningHistory = true,
                extensionDue = extensionDue, submissionUnavailable = submissionUnavailable, notice = notice, grades = grades,
            )
        }
        else -> CourseContentDetail(
            course, activity.title, activity.description, loadPreviewImage, onBack, activity,
            submission, showOpeningHistory = true, deadlineDue = dueAt,
            submissionUnavailable = submissionUnavailable, notice = notice, grades = grades,
        )
    }
}

@Composable
internal fun DashboardDeadlineDetail(
    deadline: Deadline,
    waitingForSubmission: Boolean,
    submission: SubmissionCheck?,
    inCourse: Boolean,
    submissionFailed: Boolean,
    loadPreviewImage: PreviewImageLoader,
    savedCourseReading: SavedCourseReadingLoader,
    fetchCourseReading: CourseReadingLoader,
    onBack: () -> Unit,
    notice: (@Composable () -> Unit)?,
    grades: List<ActivityGrade>,
) {
    if (waitingForSubmission) {
        ActivityDetailLoading(deadline.title, onBack, notice)
    } else if (deadline.module == "forum" && deadline.activity != null) {
        CourseForumScreen(
            deadline.course, deadline.calendarActivity(), loadPreviewImage, savedCourseReading, fetchCourseReading, onBack,
            scheduleNotice = notice, grades = grades,
        )
    } else {
        DeadlineDetail(deadline, loadPreviewImage, onBack, submission, inCourse, submissionFailed, notice, grades)
    }
}
