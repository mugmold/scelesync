package app.scelesync.data

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

internal data class CourseOutline(
    val sections: List<CourseSection>,
    val syncedAt: Instant,
    val restrictedModules: Set<RestrictedCourseModule> = emptySet(),
) {
    val readableModuleIds: Set<Long> = sections.asSequence()
        .filterNot(CourseSection::restricted)
        .flatMap { it.activities.asSequence() }
        .filterNot(CourseActivity::restricted)
        .mapTo(HashSet(), CourseActivity::id)
}

internal data class RestrictedCourseModule(val id: Long, val type: String, val instanceId: Long)

internal data class CourseSection(
    val id: Long,
    val title: String,
    val summary: String,
    val restricted: Boolean,
    val restriction: String,
    val activities: List<CourseActivity>,
)

internal data class CourseActivity(
    val id: Long,
    val title: String,
    val type: String,
    val description: String,
    val webUrl: String?,
    val restricted: Boolean,
    val restriction: String,
    val indent: Int,
    val dates: List<CourseActivityDate>,
    val files: List<AssignmentAttachment>,
    val instanceId: Long = 0,
)

internal data class CourseActivityDate(val label: String, val time: Instant)

internal fun parseCourseOutline(sections: JSONArray, courseUrl: String, syncedAt: Instant): CourseOutline {
    val restrictedModules = mutableSetOf<RestrictedCourseModule>()
    val visibleSections = sections.entries().mapNotNull { section ->
        val restriction = section.text("availabilityinfo")
        val restricted = section.isRestricted(restriction)
        val hidden = section.flag("hiddenbynumsections") == true ||
            restricted && section.flag("visible") == false && restriction.isBlank()
        val modules = if (hidden || restricted) section.optJSONArray("modules")?.entries().orEmpty()
        else section.getJSONArray("modules").entries()
        for (module in modules) {
            if (hidden || restricted || module.isRestricted(module.text("availabilityinfo"))) {
                val id = module.optLong("id")
                if (id > 0) restrictedModules.add(
                    RestrictedCourseModule(id, module.text("modname"), module.optLong("instance")),
                )
            }
        }
        if (hidden) return@mapNotNull null

        CourseSection(
            id = section.getLong("id"),
            title = section.getString("name"),
            summary = if (restricted) "" else section.text("summary"),
            restricted = restricted,
            restriction = restriction,
            activities = if (restricted) emptyList() else modules.filter { it.flag("visibleoncoursepage") != false }
                .map { it.toActivity(courseUrl) },
        )
    }
    return CourseOutline(visibleSections, syncedAt, restrictedModules)
}

internal fun JSONObject.toCourseOutline(courseUrl: String): CourseOutline {
    val outline = parseCourseOutline(getJSONArray("sections"), courseUrl, Instant.ofEpochSecond(getLong("syncedAt")))
    val storedRestrictions = if (isNull("restrictedModules")) emptyList() else getJSONArray("restrictedModules").entries()
    val restrictions = storedRestrictions.map { module ->
        RestrictedCourseModule(module.getLong("id"), module.getString("type"), module.getLong("instanceId"))
    }
    return outline.copy(restrictedModules = outline.restrictedModules + restrictions)
}

private fun JSONObject.toActivity(courseUrl: String): CourseActivity {
    val restriction = text("availabilityinfo")
    val restricted = isRestricted(restriction)

    return CourseActivity(
        id = getLong("id"),
        title = getString("name"),
        type = getString("modname"),
        description = if (restricted) "" else text("description"),
        webUrl = if (restricted || flag("noviewlink") == true) null else moodleBrowserUrl(text("url"), courseUrl),
        restricted = restricted,
        restriction = restriction,
        indent = optInt("indent").coerceIn(0, 3),
        instanceId = optLong("instance"),
        dates = if (restricted) emptyList() else optJSONArray("dates")?.entries().orEmpty().mapNotNull { date ->
            val time = date.optLong("timestamp").takeIf { it > 0 } ?: return@mapNotNull null
            CourseActivityDate(date.text("label").trim().trimEnd(':'), Instant.ofEpochSecond(time))
        },
        files = if (restricted) emptyList() else optJSONArray("contents")?.entries().orEmpty().mapNotNull { file ->
            val name = file.text("filename").trim().takeIf { it.isNotEmpty() && it != "." } ?: return@mapNotNull null
            val url = moodleBrowserUrl(file.text("fileurl"), courseUrl) ?: return@mapNotNull null
            AssignmentAttachment(name, url, file.text("filepath").trim('/'))
        },
    )
}

internal fun CourseOutline.toJson(): JSONObject = JSONObject()
    .put("syncedAt", syncedAt.epochSecond)
    .put("restrictedModules", JSONArray(restrictedModules.map {
        JSONObject().put("id", it.id).put("type", it.type).put("instanceId", it.instanceId)
    }))
    .put("sections", JSONArray(sections.map { section ->
        JSONObject().put("id", section.id)
            .put("name", section.title)
            .put("summary", section.summary)
            .put("uservisible", !section.restricted)
            .put("availabilityinfo", section.restriction)
            .put("modules", JSONArray(section.activities.map { activity ->
                JSONObject().put("id", activity.id)
                    .put("name", activity.title)
                    .put("modname", activity.type)
                    .put("instance", activity.instanceId)
                    .put("description", activity.description)
                    .put("url", activity.webUrl)
                    .put("uservisible", !activity.restricted)
                    .put("availabilityinfo", activity.restriction)
                    .put("indent", activity.indent)
                    .put("dates", JSONArray(activity.dates.map { date ->
                        JSONObject().put("label", date.label).put("timestamp", date.time.epochSecond)
                    }))
                    .put("contents", JSONArray(activity.files.map { file ->
                        JSONObject().put("filename", file.name).put("fileurl", file.url).put("filepath", file.directory)
                    }))
            }))
    }))

private fun JSONObject.text(key: String): String = (opt(key) as? String).orEmpty()

private fun JSONObject.isRestricted(restriction: String): Boolean =
    flag("uservisible")?.not() ?: (flag("visible") == false || restriction.isNotBlank())

private fun JSONObject.flag(key: String): Boolean? = when (opt(key)?.toString()?.lowercase()) {
    "true", "1" -> true
    "false", "0" -> false
    else -> null
}

private fun JSONArray.entries(): List<JSONObject> = List(length(), ::getJSONObject)
