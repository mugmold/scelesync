package app.scelesync.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoodlePreviewHtmlTest {
    private val pageUrl = "$SCELE_URL/mod/assign/view.php?id=10"

    @Test
    fun preservesAssignmentFormattingAndScrollableTables() {
        val preview = render(
            """
            <h3>Submission</h3><p>Read the <strong>rubric</strong>.</p>
            <ol start="3"><li>Draft<ul><li>References</li></ul></li></ol>
            <table><caption>Rubric</caption><tr><th>Item</th><td>Points</td></tr></table>
            <pre><code>val answer = 42</code></pre>
            <figure><img src="/image.png" alt="Diagram"><figcaption>Overview</figcaption></figure>
            """.trimIndent(),
        )

        assertEquals("Submission", preview.select("h3").text())
        assertEquals("rubric", preview.select("p strong").text())
        assertEquals("3", preview.select("ol").attr("start"))
        assertEquals("References", preview.select("ol > li ul li").text())
        assertEquals("Rubric", preview.select(".table-scroll table caption").text())
        assertEquals("Points", preview.select(".table-scroll table td").text())
        assertEquals("val answer = 42", preview.select("pre code").text())
        assertEquals("$SCELE_URL/image.png", preview.select("figure > img").attr("src"))
        assertEquals("Overview", preview.select("figcaption").text())
    }

    @Test
    fun preservesPlainTextLineBreaksAndLinks() {
        val reference = "$SCELE_URL/course/view.php?id=7"
        val preview = render("Read this:\n$reference.\n\nSubmit on time.")

        assertEquals(reference, preview.select("a").attr("href"))
        val plainText = requireNotNull(preview.selectFirst(".plain-text"))
        assertEquals("Read this:\n$reference.\n\nSubmit on time.", plainText.wholeText())
    }

    @Test
    fun opensSafeLinksWithoutKeepingActiveMarkupOrMoodleTokens() {
        val preview = render(
            """
            <style>body { display: none }</style><script>ignored()</script>
            <iframe src="https://example.com/video" title="Walkthrough"></iframe>
            <p onclick="ignored()" style="color:red">Instructions</p>
            <a href="javascript:ignored()">Invalid</a>
            <a href="/webservice/pluginfile.php/5/notes.pdf?token=fixture">Notes</a>
            <p>$SCELE_URL/webservice/pluginfile.php/6/file.pdf?token=fixture</p>
            <img src="data:image/png;base64,AAAA" alt="Embedded" onerror="ignored()">
            """.trimIndent(),
        )

        assertTrue(preview.select("script, style, iframe, [onclick], [onerror], [style]").isEmpty())
        assertFalse(preview.html().contains("fixture"))
        assertEquals(
            listOf("https://example.com/video", "$SCELE_URL/pluginfile.php/5/notes.pdf", "$SCELE_URL/pluginfile.php/6/file.pdf"),
            preview.select("a[href]").eachAttr("href"),
        )
        assertEquals("data:image/png;base64,AAAA", preview.select("img").attr("src"))
    }

    @Test
    fun keepsMoodleActionsSeparateAndFolderImagesInline() {
        val filePath = "/pluginfile.php/31/mod_folder/content/0/diagram.png?forcedownload=1"
        val preview = render(
            """
            <p style="text-align: center; color:red"><img src="$filePath" width="80" height="80"></p>
            <div class="d-flex flex-column"><a class="btn btn-primary" href="/notes">Brief</a>
              <a class="btn btn-primary" href="/rubric">Rubric</a></div>
            <p><br></p><h4 class="preview-button">Files</h4>
            """.trimIndent(),
        )

        assertTrue(preview.select(".preview-align-center > a").isEmpty())
        assertEquals("80", preview.select(".preview-image-row img").attr("width"))
        assertEquals("$SCELE_URL$filePath", preview.select(".preview-image-row img").attr("src"))
        assertEquals(listOf("Brief", "Rubric"), preview.select(".preview-actions > a.preview-button").eachText())
        assertTrue(preview.select("p:has(br), [style], h4.preview-button").isEmpty())
    }

    @Test
    fun imagesOnlyLinkWhenUsedAsButtonsToOtherContent() {
        val preview = render(
            """
            <a href="/pluginfile.php/5/diagram.png?forcedownload=1"><img src="/pluginfile.php/5/diagram.png"></a>
            <a href="/mod/page/view.php?id=12"><img src="/poster.png"></a>
            <a href="/mod/page/view.php?id=13"><img src="/label.png">Course page</a>
            <a role="button" href="/mod/page/view.php?id=14"><img src="/action.png" alt="Open activity"></a>
            <a class="btn" href="/photo.png"><img src="/photo.png"></a>
            """.trimIndent(),
        )

        assertEquals(5, preview.select("img").size)
        assertEquals(listOf("$SCELE_URL/mod/page/view.php?id=14"), preview.select("a[href]:has(img)").eachAttr("href"))
        assertEquals("Course page", preview.select("a[href]:not(:has(img))").text())
    }

    @Test
    fun forumPostProfileLinksStayAsTextWhileOtherLinksRemainInteractive() {
        val html = """
            <p><a href="/user/view.php?id=111">Forum author</a>
            $SCELE_URL/user/profile.php?id=222
            <a href="/mod/forum/discuss.php?d=10">Another thread</a></p>
        """.trimIndent()
        val preview = Jsoup.parseBodyFragment(moodlePreviewBody(html, pageUrl, allowProfileLinks = false))

        assertTrue(preview.text().contains("Forum author"))
        assertTrue(preview.text().contains("/user/profile.php"))
        assertEquals(listOf("$SCELE_URL/mod/forum/discuss.php?d=10"), preview.select("a[href]").eachAttr("href"))
    }

    private fun render(html: String): Document = Jsoup.parseBodyFragment(moodlePreviewBody(html, pageUrl))
}
