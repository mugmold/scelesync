package app.scelesync.data

import java.time.Instant
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseReadingTest {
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
