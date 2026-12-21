package app.scelesync.data

import java.time.Duration
import java.time.Instant

private val TeachingRoles = setOf("editingteacher", "teacher", "noneditingteacher", "manager", "asdos", "editingasdos", "noneditingasdos")
private val RoleRefresh = Duration.ofHours(6)
private val RoleRetry = Duration.ofMinutes(30)

internal val List<Course>.takingCourses get() = filterNot(Course::isTeaching)

internal val Course.canTrackPersonalWork get() = roleVerified && !isTeaching

internal fun Course.withRoleEvidence(gradebook: Boolean?, roles: Set<String>?, now: Instant): Course {
    val teaches = gradebook == true || roles.orEmpty().any { it.lowercase().replace("-", "") in TeachingRoles }
    val verified = teaches || gradebook == false && roles != null
    return copy(
        isTeaching = if (verified) teaches else isTeaching,
        roleRefreshAt = now.plus(if (verified) RoleRefresh else RoleRetry),
        roleVerified = roleVerified || verified,
    )
}

internal suspend fun SceleClient.refreshCourseAccess(
    token: String,
    accountId: Long,
    courses: List<Course>,
    previous: List<Course>,
    now: Instant = Instant.now(),
    checkActive: () -> Unit = {},
): List<Course> {
    val earlier = previous.associateBy(Course::id)
    val cached = courses.map { course ->
        val prior = earlier[course.id]
        course.copy(
            isTeaching = prior?.isTeaching ?: false,
            roleRefreshAt = prior?.roleRefreshAt,
            roleVerified = prior?.roleVerified ?: false,
        )
    }
    val due = cached.filter { it.roleRefreshAt?.isAfter(now) != true }
    if (due.isEmpty()) return cached

    var paused = false
    suspend fun <T> lookup(fetch: suspend () -> T): T? {
        if (paused) return null
        checkActive()
        return try {
            fetch()
        } catch (error: SceleException) {
            if (error.failure == SceleFailure.SESSION_EXPIRED) throw error
            paused = error.failure.stopsFurtherSync()
            null
        }
    }

    val gradebook = lookup { courseGradebookAccess(token, due) }.orEmpty()
    return cached.map { course ->
        if (course.roleRefreshAt?.isAfter(now) == true) return@map course
        val access = gradebook[course.id]
        val roles = if (access == true) null else lookup { ownCourseRoles(token, accountId, course.id) }
        course.withRoleEvidence(access, roles, now)
    }
}
