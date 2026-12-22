package app.scelesync.updates

import app.scelesync.data.Course
import app.scelesync.data.CourseGradeReport
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.GradeActivity
import app.scelesync.data.GradeItem
import app.scelesync.data.activity
import app.scelesync.data.SceleClient
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.SyncSectionStatus
import app.scelesync.data.canTrackPersonalWork
import app.scelesync.data.isFresh
import app.scelesync.data.isPublishedGrade
import app.scelesync.data.scoreText
import app.scelesync.data.stopsFurtherSync
import java.time.Instant

internal data class GradeSelection(
    val items: Map<Long, GradeStamp>,
    val mainCategories: Set<Long>,
    val activitiesWithMainGrade: Set<GradeActivity>,
)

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
    val scores = items.associate { it.id to it.scoreText }
    val published = individual.filter { scores.getValue(it.id).isPublishedGrade() }
    val primaryItems = individual.filter { it.itemNumber == 0 }.mapNotNull { item ->
        item.activity?.let { it to item }
    }.toMap()
    val activitiesWithMainGrade = primaryItems.filterValues { scores.getValue(it.id).isPublishedGrade() }.keys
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
            val activity = item.activity
            val primary = primaryItems[activity]
            val parent = primary?.takeIf { it.id != item.id }?.name?.notificationText()
            val titleParts = if (!parent.isNullOrBlank() && !name.equals(parent, ignoreCase = true) &&
                context.none { it.equals(parent, ignoreCase = true) }
            ) context + parent + name else context + name
            val title = if (name.isBlank()) "" else titleParts.joinToString(" · ")
            val coveredByCategory = groups.any { it in mainCategories && (it != item.categoryId || item.id !in mainIds) }
            val coveredByActivity = activity in activitiesWithMainGrade && primary?.id != item.id
            put(item.id, GradeStamp(title, scores.getValue(item.id), eligible = !coveredByCategory && !coveredByActivity,
                categoryPath = groups, activity = activity))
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
    return GradeSelection(selected, mainCategories, activitiesWithMainGrade)
}

internal fun CourseGradeReport?.publishedGradeValues(): Map<Long, String> {
    if (this == null) return emptyMap()
    if (!hasCategoryMetadata) {
        // the verified scores can still revoke an active notification while grouping is unavailable
        return items.mapNotNull { item ->
            val score = item.scoreText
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
    val status: SyncSectionStatus,
)

internal suspend fun SceleClient.syncGrades(
    token: String,
    snapshot: DashboardSnapshot,
    earlier: UpdateBaseline,
    now: Instant,
    checkActive: () -> Unit,
): GradeSync {
    val courses = snapshot.courses.filter(Course::canTrackPersonalWork)
    var baseline = earlier
    val changes = mutableListOf<SceleUpdate.GradeChanged>()
    var retry = false
    var successes = 0
    var failures = 0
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
                    successes++
                    reports.remove(course.id)
                    deniedGradeCourses += course.id
                    baseline = baseline.copy(grades = baseline.grades - course.id)
                }
                else -> {
                    failures++
                    retry = true
                    if (error.failure.stopsFurtherSync()) break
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
        successes++
        reports[course.id] = withCategories
        verifiedGrades[course.id] = withCategories.publishedGradeValues()
        val (updated, found) = baseline.checkGrades(course.id, course.title, withCategories)
        baseline = updated
        changes += found
    }
    return GradeSync(
        snapshot.copy(gradeReports = reports),
        baseline, changes, verifiedGrades, deniedGradeCourses, retry,
        if (courses.isEmpty()) SyncSectionStatus.Updated
        else SyncSectionStatus.fromResults(successes, failures, courses.size - successes - failures),
    )
}

internal fun List<SceleUpdate>.combineActivityUpdates(): List<SceleUpdate> {
    val grades = filterIsInstance<SceleUpdate.GradeChanged>().filter { it.score != null && it.activity != null }
        .groupBy { it.courseId to it.activity }
    if (grades.isEmpty()) return this

    val byGrade = mutableMapOf<Pair<Long, Long>, SceleUpdate.DeadlineChanged>()
    for (deadline in filterIsInstance<SceleUpdate.DeadlineChanged>()) {
        val candidates = grades[deadline.courseId to deadline.activity] ?: continue
        val grade = candidates.firstOrNull(SceleUpdate.GradeChanged::primary) ?: candidates.first()
        byGrade.putIfAbsent(grade.courseId to grade.itemId, deadline)
    }
    if (byGrade.isEmpty()) return this

    val merged = byGrade.values.toSet()
    return mapNotNull { update ->
        when (update) {
            is SceleUpdate.DeadlineChanged -> update.takeUnless { it in merged }
            is SceleUpdate.GradeChanged -> update.copy(deadline = byGrade[update.courseId to update.itemId])
            else -> update
        }
    }
}
