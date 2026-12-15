package app.scelesync.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

private val PreviewMarkup = Cleaner(
    Safelist.relaxed()
        .addTags("figure", "figcaption", "small", "mark", "dl", "dt", "dd", "kbd", "samp", "u")
        .addAttributes("ol", "start", "reversed")
        .addAttributes("li", "value")
        .addAttributes("th", "scope")
        .addAttributes(":all", "class")
        .addProtocols("img", "src", "data")
        .preserveRelativeLinks(true),
)
private val PlainUrl = Regex("""https?://[^\s<>"\u00a0]+""", RegexOption.IGNORE_CASE)
private val EmbeddedImage = Regex("""data:image/(?:png|jpeg|gif|webp);base64,[a-z0-9+/=]+""", RegexOption.IGNORE_CASE)
private val TextAlignment = Regex("""(?:^|;)\s*text-align\s*:\s*([a-z]+)\s*(?:;|$)""", RegexOption.IGNORE_CASE)
private val Alignments = setOf("left", "center", "right", "justify", "start", "end")

internal fun moodlePreviewBody(html: String, pageUrl: String, allowProfileLinks: Boolean = true): String {
    val original = Jsoup.parseBodyFragment(html, pageUrl)
    original.body().normalizePreviewStyles()

    for (embed in original.select("iframe, video, audio, object, embed")) {
        val source = embed.attr("src").ifBlank { embed.attr("data") }
            .ifBlank { embed.selectFirst("source[src]")?.attr("src").orEmpty() }
        val url = moodleBrowserUrl(source, pageUrl) ?: continue
        val label = embed.attr("title").ifBlank { url }

        embed.replaceWith(Element("p").also { it.appendElement("a").attr("href", url).text(label) })
    }

    val cleaned = PreviewMarkup.clean(original)
    cleaned.outputSettings().prettyPrint(false)
    val body = cleaned.body()
    body.select("p").filter { it.text().isBlank() && it.select("img").isEmpty() }.forEach(Element::remove)

    if (body.children().isEmpty()) {
        val text = body.wholeText()
        if (text.isBlank()) return ""

        body.empty().appendElement("div").addClass("plain-text").text(text)
    }

    fun resolveLink(target: String): String? {
        val url = moodleBrowserUrl(target, pageUrl) ?: return null
        return url.takeIf { allowProfileLinks || !isMoodleProfile(it) }
    }

    for (anchor in body.select("a[href]")) {
        val target = anchor.attr("href")
        val url = resolveLink(target)
        if (url == null) {
            anchor.removeAttr("href")
        } else {
            anchor.attr("href", url)
            if (anchor.children().isEmpty() && anchor.text() == target && PlainUrl.matches(target)) anchor.text(url)
        }
    }
    body.getAllElements()
        .filter { it.closest("a, pre, code, kbd, samp") == null }
        .flatMap(Element::textNodes)
        .forEach { it.linkPlainUrls(::resolveLink) }

    for (image in body.select("img")) {
        val source = image.attr("src")
        if (EmbeddedImage.matches(source)) continue

        val url = moodleBrowserUrl(source, pageUrl)
        if (url?.startsWith("https://") != true) {
            image.replaceWith(TextNode(image.attr("alt")))
            continue
        }

        image.attr("src", url)
    }

    for (anchor in body.select("a[href]:has(img)")) {
        val images = anchor.select("img")
        val destination = imageLinkAddress(anchor.attr("href"))
        val opensImageSource = destination != null && images.any { imageLinkAddress(it.attr("src")) == destination }
        val isButton = anchor.hasClass("preview-button")
        if (opensImageSource || !isButton && anchor.text().isBlank()) {
            anchor.unwrap()
        } else if (!isButton) {
            var tail = anchor
            for (image in images) {
                tail.after(image)
                tail = image
            }
        }
    }

    body.select("p").filter { it.text().isBlank() && it.select("img").isNotEmpty() }
        .forEach { it.addClass("preview-image-row") }
    body.select("table").forEach { it.wrap("""<div class="table-scroll"></div>""") }
    return body.html()
}

private fun Element.normalizePreviewStyles() {
    val buttons = select("a.btn, a[role=button]").toSet()
    val buttonGroups = select("div.d-flex").filter { group -> group.children().any { it in buttons } }.toSet()

    for (element in select("[class], [style], [align], a[role=button]")) {
        val alignment = TextAlignment.find(element.attr("style"))?.groupValues?.get(1)?.lowercase()
            ?: element.attr("align").lowercase().ifBlank {
                Alignments.firstOrNull { element.hasClass("text-$it") }.orEmpty()
            }

        element.removeAttr("class")
        if (alignment in Alignments) element.addClass("preview-align-$alignment")
        if (element in buttons) element.addClass("preview-button")
        if (element in buttonGroups) element.addClass("preview-actions")
    }
}

private fun imageLinkAddress(url: String) = url.toHttpUrlOrNull()?.newBuilder()
    ?.removeAllQueryParameters("forcedownload")?.fragment(null)?.build()

private fun isMoodleProfile(url: String): Boolean {
    val link = url.toHttpUrlOrNull() ?: return false
    return link.host == SCELE_URL.toHttpUrlOrNull()?.host &&
        link.pathSegments.takeLast(2) in listOf(listOf("user", "view.php"), listOf("user", "profile.php"))
}

private fun TextNode.linkPlainUrls(resolve: (String) -> String?) {
    val text = wholeText
    var offset = 0

    for (match in PlainUrl.findAll(text)) {
        val label = match.value.trimEnd('.', ',', ';', ':', '!', '?')
        val url = resolve(label) ?: continue

        before(TextNode(text.substring(offset, match.range.first)))
        before(Element("a").attr("href", url).text(url))
        offset = match.range.first + label.length
    }

    if (offset > 0) text(text.substring(offset))
}
