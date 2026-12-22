package app.scelesync.data

import java.time.Instant

internal const val ANNOUNCEMENT_PAGE_SIZE = 20

internal data class Announcement(
    val id: Long,
    val title: String,
    val publishedAt: Instant?,
    val contentHtml: String,
    val attachments: List<AssignmentAttachment>,
) {
    val webUrl: String get() = "$SCELE_URL/mod/forum/discuss.php?d=$id"
}

internal data class SiteNewsForum(val id: Long, val total: Int?)

internal data class AnnouncementPage(
    val items: List<Announcement>,
    val inaccessibleIds: Set<Long>,
    val partial: Boolean,
    val hasMore: Boolean,
)

internal data class AnnouncementArchive(
    val items: List<Announcement> = emptyList(),
    val forum: SiteNewsForum? = null,
    val firstPageIds: List<Long> = emptyList(),
    val nextPage: Int? = null,
    val partial: Boolean = false,
    val firstPageHasMore: Boolean = false,
    val firstPagePartial: Boolean = false,
) {
    fun refresh(currentForum: SiteNewsForum, firstPage: AnnouncementPage): AnnouncementArchive {
        if (forum?.id == currentForum.id && firstPage.partial) {
            return keepIncompletePage(firstPage).copy(forum = currentForum, firstPagePartial = true)
        }

        val currentIds = firstPage.items.map(Announcement::id)
        val latestItems = firstPage.mergeWith(emptyList())
        if (forum?.id == currentForum.id && firstPageIds == currentIds && firstPageHasMore == firstPage.hasMore) {
            val leadingIds = currentIds.toHashSet()
            return copy(
                items = firstPage.mergeWith(items.filterNot { it.id in leadingIds }),
                forum = currentForum,
                partial = firstPage.partial || (partial && !firstPagePartial),
                firstPagePartial = firstPage.partial,
            )
        }

        return AnnouncementArchive(
            items = latestItems,
            forum = currentForum,
            firstPageIds = currentIds,
            nextPage = 1.takeIf { firstPage.hasMore },
            partial = firstPage.partial,
            firstPageHasMore = firstPage.hasMore,
            firstPagePartial = firstPage.partial,
        )
    }

    fun append(page: AnnouncementPage): AnnouncementArchive {
        val pageNumber = nextPage ?: return this
        if (page.partial) return keepIncompletePage(page)

        val loadedIds = items.mapTo(HashSet(), Announcement::id)
        if (page.items.isNotEmpty() && page.items.all { it.id in loadedIds }) return keepIncompletePage(page)

        return copy(
            items = page.mergeWith(items),
            firstPageIds = firstPageIds.filterNot { it in page.inaccessibleIds },
            nextPage = if (page.hasMore) pageNumber + 1 else null,
            partial = firstPagePartial,
        )
    }

    private fun keepIncompletePage(page: AnnouncementPage): AnnouncementArchive = copy(
        items = items.filterNot { it.id in page.inaccessibleIds },
        firstPageIds = firstPageIds.filterNot { it in page.inaccessibleIds },
        partial = true,
    )

    fun withSyncedFirstPage(updated: AnnouncementArchive): AnnouncementArchive {
        val updatedForum = updated.forum ?: return updated
        val removed = (firstPageIds - updated.firstPageIds.toSet()).toSet()
        return refresh(updatedForum, AnnouncementPage(updated.items, removed, updated.firstPagePartial, updated.firstPageHasMore))
    }

    fun firstPageOnly(): AnnouncementArchive {
        if (forum == null) return copy(items = items.take(ANNOUNCEMENT_PAGE_SIZE))
        val initialIds = firstPageIds.toHashSet()
        return copy(
            items = items.filter { it.id in initialIds },
            nextPage = 1.takeIf { firstPageHasMore },
            partial = firstPagePartial,
        )
    }
}

private fun AnnouncementPage.mergeWith(previous: List<Announcement>): List<Announcement> =
    (items + previous).distinctBy(Announcement::id)
        .filterNot { it.id in inaccessibleIds }
        .sortedWith(compareByDescending<Announcement> { it.publishedAt }.thenByDescending { it.id })
