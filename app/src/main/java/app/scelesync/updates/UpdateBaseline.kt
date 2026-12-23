package app.scelesync.updates

import app.scelesync.data.CourseGradeReport
import app.scelesync.data.Deadline
import app.scelesync.data.EncryptedFile
import app.scelesync.data.GradeActivity
import app.scelesync.data.activity
import app.scelesync.data.gradeActivity
import app.scelesync.data.isPublishedGrade
import app.scelesync.data.LocalStorageException
import java.io.File
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup

internal sealed interface SceleUpdate {
    val title: String
    val courseId: Long

    data class DeadlineChanged(
        val key: String,
        override val title: String,
        val courseTitle: String,
        val dueAt: Instant,
        val futureOpening: Instant? = null,
        val previousDueAt: Instant? = null,
        val openingChange: OpeningChange? = null,
        val titleChanged: Boolean = false,
        val isNew: Boolean = false,
        override val courseId: Long,
        val activity: GradeActivity? = null,
    ) : SceleUpdate {
        val announcedOpening: Instant?
            get() = if (isNew || openingChange == OpeningChange.NO_LONGER_OPEN) futureOpening else null
    }

    data class GradeChanged(
        override val courseId: Long,
        val itemId: Long,
        override val title: String,
        val score: String?,
        val courseTitle: String,
        val kind: GradeChange = GradeChange.NEW,
        val previousScore: String? = null,
        val activity: GradeActivity? = null,
        val primary: Boolean = false,
        val deadline: DeadlineChanged? = null,
    ) : SceleUpdate

    data class DeadlineReminder(
        val delivery: ReminderDelivery,
        override val title: String,
        val courseTitle: String,
        val module: String,
        val confirmedPending: Boolean,
        override val courseId: Long,
        val submitted: Boolean = false,
    ) : SceleUpdate
}

internal enum class GradeChange { NEW, CHANGED, HIDDEN }

internal data class GradeStamp(
    val title: String,
    val score: String,
    val confirmedItem: Boolean = true,
    val eligible: Boolean = true,
    val categoryPath: List<Long> = emptyList(),
    val activity: GradeActivity? = null,
)

internal enum class OpeningChange { NOW_OPEN, NO_LONGER_OPEN }

internal data class DeadlineStamp(
    val title: String,
    val due: Long,
    val opens: Long?,
    val openingKnown: Boolean = true,
)

internal enum class DeadlineSource { ASSIGNMENT, QUIZ, CALENDAR }

internal data class DeadlineScope(val courseId: Long, val source: DeadlineSource)

internal val Deadline.scope: DeadlineScope
    get() = DeadlineScope(course.id, when (module) {
        "assign" -> DeadlineSource.ASSIGNMENT
        "quiz" -> DeadlineSource.QUIZ
        else -> DeadlineSource.CALENDAR
    })

internal data class UpdateBaseline(
    val deadlines: Map<DeadlineScope, Map<String, DeadlineStamp>> = emptyMap(),
    val grades: Map<Long, Map<Long, GradeStamp>> = emptyMap(),
    val verifiedDeadlinesAt: Map<DeadlineScope, Instant> = emptyMap(),
) {
    fun retainCourses(ids: Set<Long>) = copy(
        deadlines = deadlines.filterKeys { it.courseId in ids },
        grades = grades.filterKeys(ids::contains),
        verifiedDeadlinesAt = verifiedDeadlinesAt.filterKeys { it.courseId in ids },
    )

    fun removedDeadlineKeysFrom(previous: UpdateBaseline): Set<String> {
        val currentKeys = deadlines.values.flatMapTo(HashSet()) { it.keys }
        return previous.deadlines.values.flatMapTo(HashSet()) { scope ->
            scope.keys.filterNot(currentKeys::contains)
        }
    }

    fun changedOpeningTimesFrom(previous: UpdateBaseline): Map<String, Long?> = buildMap {
        for ((scope, earlier) in previous.deadlines) {
            val latest = deadlines[scope] ?: continue
            for ((key, old) in earlier) {
                val current = latest[key] ?: continue
                if (old.openingKnown && current.openingKnown && old.opens != current.opens) put(key, current.opens)
            }
        }
    }

    fun checkDeadlines(
        items: List<Deadline>,
        verified: Set<DeadlineScope>,
        now: Instant = Instant.now(),
        verifiedAt: Instant = now,
    ): Pair<UpdateBaseline, List<SceleUpdate.DeadlineChanged>> {
        val byScope = items.groupBy { it.scope }
        val changes = mutableListOf<SceleUpdate.DeadlineChanged>()
        val refreshed = verified.associateWith { scope ->
            val previous = deadlines[scope]
            byScope[scope].orEmpty().associate { entry ->
                val title = entry.event?.title ?: entry.title
                val stamp = DeadlineStamp(title.notificationText(), entry.dueAt.epochSecond, entry.opensAt?.epochSecond)
                if (previous != null) {
                    deadlineChange(entry, previous[entry.key], stamp, now)?.let(changes::add)
                }
                entry.key to stamp
            }
        }
        return copy(
            deadlines = deadlines + refreshed,
            verifiedDeadlinesAt = verifiedDeadlinesAt + verified.associateWith { verifiedAt },
        ) to changes
    }

    private fun deadlineChange(
        entry: Deadline,
        previous: DeadlineStamp?,
        stamp: DeadlineStamp,
        now: Instant,
    ): SceleUpdate.DeadlineChanged? {
        if (entry.dueAt <= now && previous == null) return null

        val futureOpening = entry.opensAt?.takeIf { it.isAfter(now) }
        val previousDueAt = previous?.due?.takeIf { it != stamp.due }?.let(Instant::ofEpochSecond)
        val titleChanged = previous != null && previous.title != stamp.title
        val openingChange = if (previous?.openingKnown == true) {
            val wasClosed = previous.opens?.let { Instant.ofEpochSecond(it).isAfter(now) } == true
            val isClosed = futureOpening != null
            when {
                wasClosed && !isClosed -> OpeningChange.NOW_OPEN
                !wasClosed && isClosed -> OpeningChange.NO_LONGER_OPEN
                else -> null
            }
        } else null

        if (previous != null && previousDueAt == null && openingChange == null && !titleChanged) return null
        return SceleUpdate.DeadlineChanged(
            entry.key, entry.title.notificationText(), entry.course.title.notificationText(), entry.dueAt,
            futureOpening = futureOpening,
            previousDueAt = previousDueAt,
            openingChange = openingChange,
            titleChanged = titleChanged,
            isNew = previous == null,
            courseId = entry.course.id,
            activity = entry.gradeActivity,
        )
    }

    fun checkGrades(
        courseId: Long,
        courseTitle: String,
        report: CourseGradeReport,
    ): Pair<UpdateBaseline, List<SceleUpdate.GradeChanged>> {
        // keep the last classified grades so an unavailable category table cannot expose component scores
        if (!report.hasCategoryMetadata) return this to emptyList()
        val course = courseTitle.notificationText()
        val (current, mainCategories, activitiesWithMainGrade) = report.gradeSelection()
        val previous = grades[courseId]
        val itemsById = report.items.associateBy { it.id }
        val changes = if (previous == null) emptyList() else (current.keys + previous.keys).mapNotNull { id ->
            val old = previous[id]
            val latest = current[id]
            if (latest?.eligible == false) return@mapNotNull null
            if (latest == null && (old?.confirmedItem != true ||
                old.categoryPath.any(mainCategories::contains) || old.activity in activitiesWithMainGrade)
            ) {
                return@mapNotNull null
            }
            val before = old?.takeIf(GradeStamp::eligible)?.score?.takeIf(String::isPublishedGrade)
            val after = latest?.score?.takeIf(String::isPublishedGrade)
            if (before == after) return@mapNotNull null

            val stamp = latest ?: old ?: return@mapNotNull null
            val title = stamp.title.ifBlank { old?.title.orEmpty() }
            val kind = when {
                after == null -> GradeChange.HIDDEN
                before == null -> GradeChange.NEW
                else -> GradeChange.CHANGED
            }
            val item = itemsById[id]
            SceleUpdate.GradeChanged(
                courseId, id, title, after, course, kind,
                activity = item?.activity, primary = item?.itemNumber == 0,
                previousScore = before.takeIf { kind == GradeChange.CHANGED },
            )
        }
        return copy(grades = grades + (courseId to current)) to changes
    }
}

internal fun String.notificationText(): String = if ('<' in this || '&' in this) {
    Jsoup.parseBodyFragment(this).text()
} else trim()

internal class UpdateBaselineStore(directory: File) {
    private val file = EncryptedFile(File(directory, "scele-update-baseline"))

    suspend fun read(generation: String): UpdateBaseline = withContext(Dispatchers.IO) {
        try {
            val bytes = file.read() ?: return@withContext UpdateBaseline()
            val json = JSONObject(bytes.decodeToString())
            if (json.getString("generation") != generation) return@withContext UpdateBaseline()
            val scopes = json.optJSONArray("deadlineScopes")
            val verifiedAt = mutableMapOf<DeadlineScope, Instant>()
            val deadlines = buildMap {
                for (index in 0 until (scopes?.length() ?: 0)) {
                    val row = scopes?.optJSONObject(index) ?: continue
                    val source = DeadlineSource.entries.firstOrNull { it.name == row.optString("source") } ?: continue
                    val scope = DeadlineScope(row.getLong("courseId"), source)
                    if (!row.isNull("verifiedAt")) verifiedAt[scope] = Instant.ofEpochSecond(row.getLong("verifiedAt"))
                    val entries = row.getJSONObject("items")
                    put(scope, entries.keys().asSequence().associateWith { key ->
                        val entry = entries.getJSONObject(key)
                        DeadlineStamp(
                            entry.getString("title"), entry.getLong("due"),
                            entry.optLong("opens").takeIf { !entry.isNull("opens") },
                            openingKnown = entry.has("opens"),
                        )
                    })
                }
            }
            val grades = json.getJSONObject("grades")
            val gradeStamps = grades.keys().asSequence().associate { key ->
                val scores = grades.getJSONObject(key)
                key.toLong() to buildMap {
                    for (id in scores.keys()) {
                        val stamp = scores.optJSONObject(id)
                        if (stamp?.optBoolean("courseTotal") == true || stamp?.optBoolean("categoryTotal") == true) continue
                        val item = if (stamp == null) {
                            GradeStamp("", scores.getString(id), confirmedItem = false)
                        } else {
                            val path = stamp.optJSONArray("categoryPath")
                            GradeStamp(
                                stamp.getString("title"), stamp.getString("score"),
                                stamp.optBoolean("confirmedItem", true), stamp.optBoolean("eligible", true),
                                categoryPath = if (path == null) emptyList() else List(path.length(), path::getLong),
                                activity = stamp.optString("activityModule").takeIf { it.isNotBlank() }?.let { module ->
                                    stamp.optLong("activityInstance").takeIf { it > 0 }?.let { GradeActivity(module, it) }
                                },
                            )
                        }
                        put(id.toLong(), item)
                    }
                }
            }
            UpdateBaseline(deadlines, gradeStamps, verifiedAt)
        } catch (_: LocalStorageException) {
            UpdateBaseline()
        } catch (_: JSONException) {
            UpdateBaseline()
        } catch (_: NumberFormatException) {
            UpdateBaseline()
        }
    }

    suspend fun write(generation: String, baseline: UpdateBaseline) = withContext(Dispatchers.IO) {
        val deadlines = baseline.deadlines.map { (scope, entries) ->
            val items = JSONObject(entries.mapValues { (_, stamp) ->
                JSONObject().put("title", stamp.title).put("due", stamp.due).apply {
                    if (stamp.openingKnown) put("opens", stamp.opens ?: JSONObject.NULL)
                }
            })
            JSONObject().put("courseId", scope.courseId).put("source", scope.source.name).put("items", items)
                .put("verifiedAt", baseline.verifiedDeadlinesAt[scope]?.epochSecond)
        }
        val grades = baseline.grades.mapKeys { it.key.toString() }.mapValues { (_, scores) ->
            JSONObject(scores.mapKeys { it.key.toString() }.mapValues { (_, grade) ->
                JSONObject().put("title", grade.title).put("score", grade.score)
                    .put("confirmedItem", grade.confirmedItem)
                    .put("eligible", grade.eligible)
                    .put("categoryPath", JSONArray(grade.categoryPath))
                    .put("activityModule", grade.activity?.module).put("activityInstance", grade.activity?.instanceId)
            })
        }
        val json = JSONObject().put("generation", generation).put("deadlineScopes", JSONArray(deadlines))
            .put("grades", JSONObject(grades))
        file.write(json.toString().encodeToByteArray())
    }

    suspend fun clear() = file.clear()
}
