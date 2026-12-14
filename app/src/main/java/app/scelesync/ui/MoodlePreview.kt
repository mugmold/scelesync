package app.scelesync.ui

import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.moodlePreviewBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

private const val PreviewOrigin = "https://appassets.androidplatform.net/"
private val EmptyImageBytes by lazy {
    ByteArrayOutputStream().use { output ->
        Bitmap.createBitmap(256, 1, Bitmap.Config.ARGB_8888).apply {
            compress(Bitmap.CompressFormat.PNG, 100, output)
            recycle()
        }
        output.toByteArray()
    }
}

@Composable
internal fun MoodlePreview(html: String, pageUrl: String, loadImage: PreviewImageLoader, onOpen: (String) -> Unit) {
    val body by produceState<String?>(null, html, pageUrl) {
        value = null
        value = withContext(Dispatchers.Default) { moodlePreviewBody(html, pageUrl) }
    }
    val content = body ?: return
    if (content.isBlank()) return

    val colors = MaterialTheme.colorScheme
    val document = remember(content, colors) { previewDocument(content, colors) }
    val zoom = (LocalDensity.current.fontScale * 100).roundToInt().coerceAtLeast(1)
    val open by rememberUpdatedState(onOpen)
    val fetchImage by rememberUpdatedState(loadImage)

    key(document) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp),
            factory = { context ->
                WebView(context).apply {
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    isVerticalScrollBarEnabled = false
                    overScrollMode = View.OVER_SCROLL_NEVER

                    settings.apply {
                        javaScriptEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        textZoom = zoom
                    }
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)

                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            if (request.isForMainFrame || request.method != "GET" || request.url.scheme != "https") {
                                return null
                            }

                            val image = runBlocking { fetchImage(request.url.toString()) }
                            return WebResourceResponse(
                                image?.contentType ?: "image/png",
                                null,
                                ByteArrayInputStream(image?.bytes ?: EmptyImageBytes),
                            )
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val url = request.url
                            if (request.isForMainFrame && (url.scheme == "https" || url.scheme == "http")) {
                                open(url.toString())
                            }
                            return true
                        }
                    }
                    loadDataWithBaseURL(PreviewOrigin, document, "text/html", null, PreviewOrigin)
                }
            },
            update = { view ->
                if (view.settings.textZoom != zoom) view.settings.textZoom = zoom
            },
            onRelease = { view ->
                view.stopLoading()
                view.destroy()
            },
        )
    }
}

private fun previewDocument(body: String, colors: ColorScheme): String = """
    <!doctype html>
    <html>
    <head>
      <meta charset="utf-8">
      <meta name="viewport" content="width=device-width, initial-scale=1">
      <meta name="referrer" content="no-referrer">
      <meta http-equiv="Content-Security-Policy"
            content="default-src 'none'; img-src https: data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
      <style>
        :root { color-scheme: dark; }
        body {
          margin: 0;
          color: ${colors.onSurface.css()};
          font: 1rem/1.6 system-ui, sans-serif;
          overflow-wrap: anywhere;
        }
        body > :first-child { margin-top: 0; }
        body > :last-child { margin-bottom: 0; }
        h1, h2, h3, h4, h5, h6 { line-height: 1.25; margin: 1.2em 0 0.45em; }
        h1 { font-size: 1.5em; }
        h2 { font-size: 1.32em; }
        h3 { font-size: 1.15em; }
        h4, h5, h6 { font-size: 1em; }
        p, ul, ol, dl, pre, blockquote, figure, .table-scroll { margin: 0 0 0.9em; }
        ul, ol { padding-inline-start: 1.5em; }
        li + li { margin-top: 0.25em; }
        li > p, li > ul, li > ol { margin: 0.35em 0; }
        a { color: ${colors.primary.css()}; text-underline-offset: 0.15em; }
        .preview-align-left { text-align: left; }
        .preview-align-center { text-align: center; }
        .preview-align-right { text-align: right; }
        .preview-align-justify { text-align: justify; }
        .preview-align-start { text-align: start; }
        .preview-align-end { text-align: end; }
        .preview-actions { display: flex; flex-direction: column; gap: 0.55em; margin: 0 0 1.15em; }
        .preview-button { display: inline-block; padding: 0.55em 0.8em; border-radius: 8px; }
        .preview-button { color: ${colors.onPrimary.css()}; background: ${colors.primary.css()}; text-align: center; font-weight: 600; text-decoration: none; }
        @media (min-width: 720px) {
          .preview-actions { flex-direction: row; }
          .preview-actions > .preview-button { flex: 1; }
        }
        strong, b { font-weight: 700; }
        img { display: inline-block; max-width: 100%; height: auto; border-radius: 6px; vertical-align: middle; }
        p.preview-image-row { line-height: 0; margin-bottom: 0; }
        figcaption, caption { color: ${colors.onSurfaceVariant.css()}; font-size: 0.9em; }
        blockquote { padding: 0.2em 0.85em; border-inline-start: 3px solid ${colors.outline.css()}; }
        blockquote > :last-child, td > :last-child, th > :last-child { margin-bottom: 0; }
        pre, code, kbd, samp { font-family: ui-monospace, monospace; }
        pre, code, kbd { background: ${colors.surfaceContainer.css()}; border-radius: 6px; }
        code, kbd { padding: 0.12em 0.28em; }
        pre { overflow-x: auto; padding: 0.8em; }
        pre code { padding: 0; }
        hr { border: 0; border-top: 1px solid ${colors.outlineVariant.css()}; margin: 1em 0; }
        .table-scroll { max-width: 100%; overflow-x: auto; }
        table { width: 100%; border-collapse: collapse; font-size: 0.94em; }
        th, td { min-width: 5.5em; padding: 0.55em 0.65em; border: 1px solid ${colors.outlineVariant.css()}; text-align: start; vertical-align: top; overflow-wrap: normal; }
        th, tbody tr:nth-child(even) { background: ${colors.surfaceContainer.css()}; }
        .plain-text { white-space: pre-wrap; }
      </style>
    </head>
    <body>$body</body>
    </html>
""".trimIndent()

private fun Color.css(): String = "#${toArgb().toUInt().toString(16).padStart(8, '0').takeLast(6)}"
