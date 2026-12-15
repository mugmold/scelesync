package app.scelesync.data

import java.time.Instant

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
            val topicsById = (discussions + page.discussions).associateBy(ForumDiscussion::id)
            return copy(
                discussions = topicsById.values.toList(),
                hasMore = page.hasMore,
                partial = partial || page.partial,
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
