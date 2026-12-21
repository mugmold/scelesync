package app.scelesync.data

import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CourseContentRepository(
    private val client: SceleClient,
    private val cache: CourseReaderCache,
    private val imageCache: PreviewImageCache,
) {
    private data class ReaderCheck(val nextCheck: Instant, val error: SceleException? = null)

    private val nextChecks = mutableMapOf<CourseReadRequest, ReaderCheck>()
    private val refreshLock = Mutex()

    suspend fun saved(token: String, request: CourseReadRequest, canRead: () -> Boolean): SavedCourseReading? {
        if (!canRead()) return null
        return cache.readForDisplay(token, request).takeIf { canRead() }
    }

    suspend fun fetch(
        token: String,
        request: CourseReadRequest,
        force: Boolean,
        onSyncing: () -> Unit,
        canRead: () -> Boolean,
    ): CourseReading? = refreshLock.withLock {
        if (!canRead()) throw SceleException(SceleFailure.ACCESS_DENIED)

        val key = if (request is CourseReadRequest.Forum) request.copy(forumId = null) else request
        val paging = request is CourseReadRequest.Forum && request.page > 0
        val now = Instant.now()
        val check = nextChecks[key].takeUnless { paging }
        if (!force && check != null && check.nextCheck.isAfter(now)) {
            check.error?.let { throw it }
            return@withLock null
        }

        val entry = cache.read(token, request)
        if (!canRead()) throw SceleException(SceleFailure.ACCESS_DENIED)
        if (!force && check == null && entry != null && entry.savedAt.isFresh(now)) {
            if (paging) return@withLock entry.reading
            nextChecks[key] = ReaderCheck(entry.savedAt.plusSeconds(CACHE_LIFETIME_SECONDS))
            return@withLock null
        }

        onSyncing()
        try {
            val reading = client.readCourseContent(token, request)
            if (!canRead()) throw SceleException(SceleFailure.ACCESS_DENIED)

            val partial = when (reading) {
                is CourseReading.Forum -> reading.partial
                is CourseReading.Thread -> reading.partial
                is CourseReading.Page -> false
            }
            val saved = !partial && cache.write(token, request, reading, canRead)
            if (!canRead()) throw SceleException(SceleFailure.ACCESS_DENIED)
            if (!paging) {
                val nextCheck = if (saved) Instant.now().plusSeconds(CACHE_LIFETIME_SECONDS) else refreshRetryAt(null)
                nextChecks[key] = ReaderCheck(nextCheck)
            }
            reading
        } catch (error: SceleException) {
            if (canRead()) {
                if (!paging) nextChecks[key] = ReaderCheck(refreshRetryAt(error), error)
                if (error.failure == SceleFailure.ACCESS_DENIED) {
                    if (request is CourseReadRequest.Forum) {
                        nextChecks.keys.removeAll { it is CourseReadRequest.Thread &&
                            it.courseId == request.courseId && it.moduleId == request.moduleId }
                    }
                    cache.forget(request)
                }
            }
            throw error
        }
    }

    suspend fun loadImage(token: String, url: String, isCurrent: () -> Boolean): PreviewImage? {
        val cached = imageCache.read(token, url)
        if (!isCurrent()) return null
        if (cached?.isFresh(Instant.now()) == true) return cached.image

        val result = client.previewImage(token, url)
        if (!isCurrent()) return null
        val image = when (result) {
            is PreviewImageResult.Loaded -> {
                imageCache.write(token, url, result.image, isCurrent)
                result.image
            }
            PreviewImageResult.Missing -> {
                imageCache.forget(token, url)
                null
            }
            PreviewImageResult.Unavailable -> cached?.image
        }
        return image.takeIf { isCurrent() }
    }

    suspend fun retainActivities(courseId: Long, readable: Set<Long>) {
        nextChecks.keys.removeAll { it.courseId == courseId && it.moduleId !in readable }
        cache.retainActivities(courseId, readable)
    }

    fun retainCourseSchedules(enrolled: Set<Long>) {
        nextChecks.keys.removeAll { it.courseId !in enrolled }
    }

    suspend fun retainCourses(enrolled: Set<Long>) {
        retainCourseSchedules(enrolled)
        cache.retainCourses(enrolled)
    }

    suspend fun clear() {
        nextChecks.clear()
        cache.clear()
        imageCache.clear()
    }
}
