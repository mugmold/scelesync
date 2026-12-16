package app.scelesync.data

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

internal data class GradeOverview(val totals: Map<Long, String>, val syncedAt: Instant)

internal data class CourseGradeReport(
    val items: List<GradeItem>,
    val syncedAt: Instant,
    val categories: Map<Long, GradeCategory> = emptyMap(),
    val hasCategoryMetadata: Boolean = true,
)

internal data class GradeCategory(val name: String, val parentId: Long?)

internal sealed interface GradeReportRow {
    val depth: Int

    data class Category(val id: Long, val name: String, override val depth: Int) : GradeReportRow
    data class Item(val grade: GradeItem, override val depth: Int) : GradeReportRow
}

internal data class GradeItem(
    val id: Long,
    val name: String,
    val type: String,
    val module: String,
    val grade: String,
    val range: String,
    val percentage: String,
    val feedback: String,
    val categoryId: Long? = null,
    val categoryInstanceId: Long? = null,
)

internal fun CourseGradeReport.rows(): List<GradeReportRow> = buildList {
    val rootId = items.firstOrNull { it.type == "course" }?.categoryInstanceId
        ?: categories.entries.firstOrNull { it.value.parentId == null }?.key
    val knownCategoryIds = categories.keys + items.filter { it.type == "category" }.mapNotNull(GradeItem::categoryInstanceId)
    var previousPath = emptyList<Long>()
    for (item in items) {
        if (item.type == "course") continue
        val path = mutableListOf<Long>()
        val seen = HashSet<Long>()
        var categoryId = if (item.type == "category") item.categoryInstanceId else item.categoryId
        if (rootId == null && categoryId !in knownCategoryIds) categoryId = null
        while (categoryId != null && categoryId != rootId && seen.add(categoryId)) {
            path.add(categoryId)
            categoryId = categories[categoryId]?.parentId
        }
        path.reverse()
        val shared = path.zip(previousPath).takeWhile { (a, b) -> a == b }.size
        for (depth in shared until path.size) {
            val id = path[depth]
            add(GradeReportRow.Category(id, categories[id]?.name.orEmpty(), depth))
        }
        val depth = if (item.type == "category") (path.size - 1).coerceAtLeast(0) else path.size
        add(GradeReportRow.Item(item, depth))
        previousPath = path
    }
}

internal fun gradeCategories(table: JSONArray): Map<Long, GradeCategory> = buildMap {
    val ancestors = mutableMapOf<Int, Long>()
    for (index in 0 until table.length()) {
        val cell = table.optJSONObject(index)?.optJSONObject("itemname") ?: continue
        val id = cell.optString("id").takeIf { it.startsWith("cat_") }
            ?.removePrefix("cat_")?.substringBefore('_')?.toLongOrNull() ?: continue
        val level = cell.optString("class").split(' ').firstNotNullOfOrNull {
            it.takeIf { token -> token.startsWith("level") }?.removePrefix("level")?.toIntOrNull()
        } ?: continue
        val parent = ancestors[level - 1]
        ancestors.keys.removeAll { it >= level }
        ancestors[level] = id
        val name = Jsoup.parseBodyFragment(cell.optString("content")).text()
        put(id, GradeCategory(name, parent))
    }
}

internal fun GradeOverview.toJson(): JSONObject = JSONObject()
    .put("syncedAt", syncedAt.epochSecond)
    .put("totals", JSONObject(totals.mapKeys { it.key.toString() }))

internal fun JSONObject.toGradeOverview(): GradeOverview {
    val totals = getJSONObject("totals")
    return GradeOverview(
        totals.keys().asSequence().associate { it.toLong() to totals.getString(it) },
        Instant.ofEpochSecond(getLong("syncedAt")),
    )
}

internal fun CourseGradeReport.toJson(): JSONObject = JSONObject()
    .put("syncedAt", syncedAt.epochSecond)
    .put("hasCategoryMetadata", hasCategoryMetadata)
    .put("categories", JSONArray(categories.map { (id, category) ->
        JSONObject().put("id", id).put("name", category.name).put("parent", category.parentId)
    }))
    .put("items", JSONArray(items.map { item ->
        JSONObject().put("id", item.id).put("name", item.name).put("type", item.type).put("module", item.module)
            .put("grade", item.grade).put("range", item.range).put("percentage", item.percentage)
            .put("feedback", item.feedback).put("categoryId", item.categoryId)
            .put("categoryInstanceId", item.categoryInstanceId)
    }))

internal fun JSONObject.toCourseGradeReport(): CourseGradeReport {
    val items = getJSONArray("items")
    val categoryRows = optJSONArray("categories") ?: JSONArray()
    val categories = (0 until categoryRows.length()).associate { index ->
        val row = categoryRows.getJSONObject(index)
        row.getLong("id") to GradeCategory(row.getString("name"), row.optLong("parent").takeIf { it > 0 })
    }
    return CourseGradeReport(List(items.length()) { index ->
        val item = items.getJSONObject(index)
        GradeItem(
            item.getLong("id"), item.getString("name"), item.getString("type"), item.getString("module"),
            item.getString("grade"), item.getString("range"), item.getString("percentage"), item.getString("feedback"),
            item.optLong("categoryId").takeIf { it > 0 }, item.optLong("categoryInstanceId").takeIf { it > 0 },
        )
    }, Instant.ofEpochSecond(getLong("syncedAt")), categories, optBoolean("hasCategoryMetadata"))
}
