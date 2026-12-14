package app.scelesync.ui

import android.text.Html
import android.text.style.URLSpan
import android.util.Patterns
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import app.scelesync.data.moodleBrowserUrl

@Composable
internal fun AssignmentText(html: String, assignmentUrl: String, onOpen: (String) -> Unit) {
    val open by rememberUpdatedState(onOpen)
    val color = MaterialTheme.colorScheme.primary
    val text = remember(html, assignmentUrl, color) {
        val parsed = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT)
        val rangeStyle = TextLinkStyles(style = SpanStyle(color = color, textDecoration = TextDecoration.Underline))
        val original = parsed.toString()
        val start = original.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val end = original.indexOfLast { !it.isWhitespace() } + 1
        val spans = parsed.getSpans(0, parsed.length, URLSpan::class.java)
        buildAnnotatedString {
            append(original.substring(start, end).replace('\uFFFC', '□'))
            fun annotate(raw: String, from: Int, to: Int) {
                val left = maxOf(from, start) - start
                val right = minOf(to, end) - start
                if (left >= right) return
                val url = moodleBrowserUrl(raw, assignmentUrl) ?: return
                addLink(LinkAnnotation.Url(url, rangeStyle) { open(url) }, left, right)
            }
            for (span in spans) {
                annotate(span.url, parsed.getSpanStart(span), parsed.getSpanEnd(span))
            }
            val urls = Patterns.WEB_URL.matcher(original)
            while (urls.find()) {
                val candidate = urls.group() ?: continue
                if (!candidate.startsWith("https://", true) && !candidate.startsWith("http://", true)) continue
                if (spans.any { parsed.getSpanStart(it) < urls.end() && parsed.getSpanEnd(it) > urls.start() }) continue
                annotate(candidate, urls.start(), urls.end())
            }
        }
    }
    Text(text, style = MaterialTheme.typography.bodyLarge)
}
