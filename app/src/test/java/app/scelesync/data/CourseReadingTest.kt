package app.scelesync.data

import java.time.Instant
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseReadingTest {
    @Test
    fun forumIntroductionUsesTheCourseDescriptionWhenMoodleSendsEmptyMarkup() {
        val fallback = "<p>Instructions from the course outline</p>"
        val image = "<p><img src=\"https://example.test/assignment.png\"></p>"

        assertEquals(fallback, forumIntroduction("<p><br>&nbsp;</p>", fallback))
        assertEquals(image, forumIntroduction(image, fallback))
        assertEquals("", forumIntroduction(null, "<div><br></div>"))
    }

    @Test
    fun aPageOfExistingThreadsStillAllowsLoadingTheNextPage() {
        val first = CourseReading.Forum(
            forumId = 7,
            description = "Course forum",
            files = emptyList(),
            discussions = (1L..8L).map { discussion(it) },
            hasMore = true,
            partial = false,
        )
        val repeated = first.copy(discussions = first.discussions.map { it.copy(replyCount = 2) })
        val combined = first.append(repeated)

        assertTrue(combined.hasMore)
        assertEquals(first.discussions.map(ForumDiscussion::id), combined.discussions.map(ForumDiscussion::id))
        assertEquals(2, combined.discussions.first().replyCount)

        val lastPage = first.copy(discussions = listOf(discussion(9)), hasMore = false)
        val complete = combined.append(lastPage)
        assertEquals((1L..9L).toList(), complete.discussions.map(ForumDiscussion::id))
        assertFalse(complete.hasMore)
    }

    @Test
    fun anIncompleteForumPageKeepsThePreviouslyLoadedThreadsAndAllowsARetry() {
        val first = CourseReading.Forum(7, "", emptyList(), (1L..8L).map(::discussion), true, false)
        val older = first.copy(discussions = listOf(discussion(9)), hasMore = false, partial = true)
        val waiting = first.append(older)
        assertEquals(first.discussions, waiting.discussions)
        assertTrue(waiting.hasMore)
        assertTrue(waiting.partial)
    }

    @Test
    fun aPageFromAnotherForumKeepsTheCurrentListUntilTheRightPageArrives() {
        val first = CourseReading.Forum(7, "", emptyList(), listOf(discussion(1)), true, false)
        val mismatched = first.copy(forumId = 9, discussions = listOf(discussion(2)), hasMore = false)

        val pending = first.append(mismatched)
        assertEquals(listOf(1L), pending.discussions.map(ForumDiscussion::id))
        assertTrue(pending.hasMore)
        assertTrue(pending.partial)

        val recovered = pending.append(mismatched.copy(forumId = first.forumId))
        assertEquals(listOf(1L, 2L), recovered.discussions.map(ForumDiscussion::id))
        assertFalse(recovered.hasMore)
        assertFalse(recovered.partial)
    }

    @Test
    fun cachedDataStaysFreshForFiveMinutes() {
        val savedAt = Instant.parse("2026-12-16T10:00:00Z")

        assertTrue(savedAt.isFresh(savedAt.plusSeconds(299)))
        assertFalse(savedAt.isFresh(savedAt.plusSeconds(300)))
        assertFalse(savedAt.isFresh(savedAt.minusSeconds(1)))
        assertFalse(null.isFresh(savedAt))
    }

    @Test
    fun unchangedForumOrderKeepsEarlierPagesWhileUpdatingThreadMetadata() {
        val first = CourseReading.Forum(7, "", emptyList(), (1L..8L).map(::discussion), true, false)
        val older = first.copy(discussions = listOf(discussion(9)), hasMore = false)
        val edited = first.copy(discussions = first.discussions.map { it.copy(replyCount = 2) })

        assertTrue(first.sameFirstPageOrder(edited))
        val refreshed = first.append(older).updateFirstPage(edited)
        assertEquals((1L..9L).toList(), refreshed.discussions.map(ForumDiscussion::id))
        assertEquals(2, refreshed.discussions.first().replyCount)
        assertFalse(refreshed.hasMore)
        assertFalse(first.sameFirstPageOrder(edited.copy(discussions = edited.discussions.reversed())))
    }

    @Test
    fun cachedImageKeepsItsOriginalBytesTypeAndFetchTime() {
        val fetchedAt = Instant.parse("2026-12-15T10:00:00Z")
        val cached = CachedPreviewImage(PreviewImage("image/webp", byteArrayOf(2, 4, 6)), fetchedAt)
        val restored = CachedPreviewImage.decode(cached.encode())

        assertEquals(fetchedAt, restored.fetchedAt)
        assertEquals("image/webp", restored.image.contentType)
        assertArrayEquals(cached.image.bytes, restored.image.bytes)
        assertTrue(restored.isFresh(fetchedAt.plusSeconds(60)))
        assertFalse(restored.isFresh(fetchedAt.plusSeconds(24 * 60 * 60)))
    }

    private fun discussion(id: Long) = ForumDiscussion(id, "Discussion $id", null, null, 0, false, false)
}
