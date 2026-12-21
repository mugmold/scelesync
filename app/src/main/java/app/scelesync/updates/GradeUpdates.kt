package app.scelesync.updates

import app.scelesync.data.Course
import app.scelesync.data.CourseGradeReport
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.GradeItem
import app.scelesync.data.SceleClient
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.canTrackPersonalWork
import app.scelesync.data.isFresh
import app.scelesync.data.stopsFurtherSync
import java.time.Instant

internal data class GradeSelection(val items: Map<Long, GradeStamp>, val mainCategories: Set<Long>)

internal fun CourseGradeReport.gradeSelection(): GradeSelection {
    val root = items.firstOrNull { it.type == "course" }?.categoryInstanceId
    val names = categories.mapValues { (_, category) -> category.name.notificationText() }
    val paths = mutableMapOf<Long?, List<Long>>()
    fun path(id: Long?): List<Long> = paths.getOrPut(id) {
        val ancestors = linkedSetOf<Long>()
        var next = id
        while (next != null && next != root && next in categories && ancestors.add(next)) {
            next = categories[next]?.parentId
        }
        ancestors.toList().asReversed()
    }

    val individual = items.filter { it.type == "mod" || it.type == "manual" }
    val scores = items.associate { it.id to it.grade.notificationText() }
    val published = individual.filter { scores.getValue(it.id).isPublishedGrade() }
    val mainItems = published.filter { item ->
        item.categoryId in path(item.categoryId) && item.name.matchesCategory(names[item.categoryId])
    }
    val mainIds = mainItems.mapTo(hashSetOf(), GradeItem::id)
    val mainCategories = mainItems.mapNotNullTo(hashSetOf(), GradeItem::categoryId)
    val gradedCategories = published.flatMapTo(hashSetOf()) { path(it.categoryId) }
    val subtotals = items.filter { it.type == "category" && !names[it.categoryInstanceId].isNullOrBlank() }
    val categoriesWithPublishedSubtotals = subtotals.filter { scores.getValue(it.id).isPublishedGrade() }
        .flatMapTo(hashSetOf()) { path(it.categoryInstanceId).dropLast(1) }

    val selected = buildMap {
        for (item in individual) {
            val groups = path(item.categoryId)
            val name = item.name.notificationText()
            val groupNames = groups.mapNotNull(names::get).filter(String::isNotBlank)
            val context = if (item.name.matchesCategory(groupNames.lastOrNull())) groupNames.dropLast(1) else groupNames
            val title = if (name.isBlank()) "" else (context + name).joinToString(" · ")
            val covered = groups.any { it in mainCategories && (it != item.categoryId || item.id !in mainIds) }
            put(item.id, GradeStamp(title, scores.getValue(item.id), eligible = !covered, categoryPath = groups))
        }
        for (subtotal in subtotals) {
            val id = subtotal.categoryInstanceId ?: continue
            val groups = path(id)
            val name = names[id]?.takeIf(String::isNotBlank) ?: continue
            if (id !in groups) continue

            val title = (groups.dropLast(1).mapNotNull(names::get).filter(String::isNotBlank) + "$name subtotal")
                .joinToString(" · ")
            val covered = id in gradedCategories || id in categoriesWithPublishedSubtotals ||
                groups.any(mainCategories::contains)
            put(subtotal.id, GradeStamp(title, scores.getValue(subtotal.id), eligible = !covered, categoryPath = groups))
        }
    }
    return GradeSelection(selected, mainCategories)
}

internal fun CourseGradeReport?.publishedGradeValues(): Map<Long, String> {
    if (this == null) return emptyMap()
    if (!hasCategoryMetadata) {
        // the verified scores can still revoke an active notification while grouping is unavailable
        return items.mapNotNull { item ->
            val score = item.grade.notificationText()
            if (item.type != "course" && score.isPublishedGrade()) item.id to score else null
        }.toMap()
    }
    return gradeSelection().items.filterValues { it.eligible && it.score.isPublishedGrade() }
        .mapValues { (_, stamp) -> stamp.score }
}

private fun String.matchesCategory(category: String?): Boolean =
    !category.isNullOrBlank() && notificationText().equals(category, ignoreCase = true)


internal data class GradeSync(
    val snapshot: DashboardSnapshot,
    val baseline: UpdateBaseline,
    val updates: List<SceleUpdate.GradeChanged>,
    val verified: Map<Long, Map<Long, String>>,
    val deniedCourses: Set<Long>,
    val retry: Boolean,
)

internal suspend fun SceleClient.syncGrades(
    token: String,
    snapshot: DashboardSnapshot,
    earlier: UpdateBaseline,
    now: Instant,
    checkActive: () -> Unit,
): GradeSync {
    val courses = snapshot.courses.filter(Course::canTrackPersonalWork)
    val enrolled = courses.mapTo(HashSet(), Course::id)
    var baseline = earlier
    val changes = mutableListOf<SceleUpdate.GradeChanged>()
    var blocked = false
    var retry = false
    val reports = snapshot.gradeReports.toMutableMap()
    val verifiedGrades = mutableMapOf<Long, Map<Long, String>>()
    val deniedGradeCourses = mutableSetOf<Long>()
    for (course in courses) {
        checkActive()
        val previous = reports[course.id]
        val report = try {
            if (previous != null && previous.syncedAt.isFresh(now)) {
                previous
            } else {
                gradeReport(token, snapshot.account.id, course.id, includeCategories = false)
            }
        } catch (error: SceleException) {
            when (error.failure) {
                SceleFailure.SESSION_EXPIRED -> throw error
                SceleFailure.ACCESS_DENIED -> {
                    reports.remove(course.id)
                    deniedGradeCourses += course.id
                    baseline = baseline.copy(grades = baseline.grades - course.id)
                }
                else -> {
                    retry = true
                    if (error.failure.stopsFurtherSync()) {
                        blocked = true
                        break
                    }
                }
            }
            continue
        }
        val withCategories = if (!report.hasCategoryMetadata && previous?.hasCategoryMetadata == true &&
            previous.items.map { it.categoryId to it.categoryInstanceId } ==
            report.items.map { it.categoryId to it.categoryInstanceId }
        ) {
            report.copy(categories = previous.categories, hasCategoryMetadata = true)
        } else if (!report.hasCategoryMetadata) {
            checkActive()
            loadGradeCategories(token, snapshot.account.id, course.id, report)
        } else {
            report
        }
        reports[course.id] = withCategories
        verifiedGrades[course.id] = withCategories.publishedGradeValues()
        val (updated, found) = baseline.checkGrades(course.id, course.title, withCategories)
        baseline = updated
        changes += found
    }
    var overview = snapshot.gradeOverview
    if (courses.isNotEmpty() && !blocked && !overview?.syncedAt.isFresh(now)) {
        checkActive()
        try {
            overview = gradeOverview(token, snapshot.account.id, enrolled)
        } catch (error: SceleException) {
            when (error.failure) {
                SceleFailure.SESSION_EXPIRED -> throw error
                SceleFailure.ACCESS_DENIED -> overview = null
                else -> retry = true
            }
        }
    }
    return GradeSync(
        snapshot.copy(gradeReports = reports, gradeOverview = overview),
        baseline, changes, verifiedGrades, deniedGradeCourses, retry,
    )
}
