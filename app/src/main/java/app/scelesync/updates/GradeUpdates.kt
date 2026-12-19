package app.scelesync.updates

import app.scelesync.data.CourseGradeReport
import app.scelesync.data.GradeItem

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

internal fun CourseGradeReport?.publishedGradeValues(): Map<Long, String> =
    this?.gradeSelection()?.items.orEmpty().filterValues { it.eligible && it.score.isPublishedGrade() }
        .mapValues { (_, stamp) -> stamp.score }

private fun String.matchesCategory(category: String?): Boolean =
    !category.isNullOrBlank() && notificationText().equals(category, ignoreCase = true)
