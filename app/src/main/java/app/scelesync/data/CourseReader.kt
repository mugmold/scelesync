package app.scelesync.data

import java.time.Instant
import org.jsoup.Jsoup

internal const val COURSE_FORUM_PAGE_SIZE = 8

internal sealed interface CourseReadRequest {
    val courseId: Long
    val moduleId: Long

    data class Forum(
        override val courseId: Long,
        override val moduleId: Long,
        val page: Int = 0,
        val forumId: Long? = null,
    ) : CourseReadRequest

    data class Thread(
        override val courseId: Long,
        override val moduleId: Long,
        val discussionId: Long,
        val forumId: Long,
    ) : CourseReadRequest
    data class Page(override val courseId: Long, override val moduleId: Long) : CourseReadRequest
}

internal sealed interface CourseReading {
    data class Forum(
        val forumId: Long,
        val description: String,
        val files: List<AssignmentAttachment>,
        val discussions: List<ForumDiscussion>,
        val hasMore: Boolean,
        val partial: Boolean,
    ) : CourseReading {
        fun append(page: Forum): Forum {
            if (page.partial || forumId != page.forumId) return copy(partial = true)

            val topicsById = (discussions + page.discussions).associateBy(ForumDiscussion::id)
            return copy(
                discussions = topicsById.values.toList(),
                hasMore = page.hasMore,
                partial = false,
            )
        }

        fun sameFirstPageOrder(other: Forum): Boolean = forumId == other.forumId &&
            discussions.take(COURSE_FORUM_PAGE_SIZE).map(ForumDiscussion::id) ==
            other.discussions.take(COURSE_FORUM_PAGE_SIZE).map(ForumDiscussion::id)

        fun updateFirstPage(first: Forum): Forum {
            val firstIds = first.discussions.mapTo(HashSet(), ForumDiscussion::id)
            return first.copy(
                discussions = first.discussions + discussions.filterNot { it.id in firstIds },
                hasMore = hasMore,
                partial = partial || first.partial,
            )
        }

        fun firstPageOnly(): Forum = copy(
            discussions = discussions.take(COURSE_FORUM_PAGE_SIZE),
            hasMore = hasMore || discussions.size > COURSE_FORUM_PAGE_SIZE,
        )
    }

    data class Thread(val posts: List<ForumPost>, val partial: Boolean) : CourseReading
    data class Page(val html: String, val files: List<AssignmentAttachment>) : CourseReading
}

internal data class SavedCourseReading(
    val reading: CourseReading,
    val savedAt: Instant,
    val firstForumPage: CourseReading.Forum? = null,
    val lastForumPage: Int = 0,
)

internal data class ForumDiscussion(
    val id: Long,
    val subject: String,
    val author: String?,
    val createdAt: Instant?,
    val replyCount: Int,
    val pinned: Boolean,
    val locked: Boolean,
)

internal data class ForumPost(
    val id: Long,
    val parentId: Long?,
    val subject: String,
    val author: String?,
    val createdAt: Instant?,
    val modifiedAt: Instant?,
    val html: String,
    val files: List<AssignmentAttachment>,
    val deleted: Boolean,
    val privateReply: Boolean,
)

internal fun forumThreadUrl(discussionId: Long): String = "$SCELE_URL/mod/forum/discuss.php?d=$discussionId"
internal fun forumModuleUrl(moduleId: Long): String = "$SCELE_URL/mod/forum/view.php?id=$moduleId"
internal fun pageModuleUrl(moduleId: Long): String = "$SCELE_URL/mod/page/view.php?id=$moduleId"

internal fun forumIntroduction(primary: String?, fallback: String): String =
    listOfNotNull(primary, fallback).firstOrNull { html ->
        if (html.isBlank()) return@firstOrNull false
        val body = Jsoup.parseBodyFragment(html).body()
        body.text().isNotBlank() || body.selectFirst("img[src], iframe[src], video, audio, object[data], embed[src]") != null
    }.orEmpty()
