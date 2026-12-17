package app.scelesync.ui

import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.scelesync.R
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.moodlePreviewBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

private const val PreviewOrigin = "https://appassets.androidplatform.net/"
private const val PreviewLoadingDelayMs = 150L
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
internal fun MoodlePreview(
    html: String,
    pageUrl: String,
    loadImage: PreviewImageLoader,
    onOpen: (String) -> Unit,
    allowProfileLinks: Boolean = true,
) {
    var body by remember(html, pageUrl, allowProfileLinks) { mutableStateOf<String?>(null) }
    LaunchedEffect(html, pageUrl, allowProfileLinks) {
        body = withContext(Dispatchers.Default) { moodlePreviewBody(html, pageUrl, allowProfileLinks) }
    }
    val content = body
    if (content?.isBlank() == true) return

    val colors = MaterialTheme.colorScheme
    val document = remember(content, colors) { content?.let { previewDocument(it, colors) } }
    var status by remember(html, pageUrl, document) { mutableStateOf(PreviewStatus.Loading) }
    var showLoading by remember(html, pageUrl) { mutableStateOf(false) }

    LaunchedEffect(html, pageUrl, status) {
        showLoading = false
        if (status == PreviewStatus.Loading) {
            delay(PreviewLoadingDelayMs)
            showLoading = true
        }
    }

    Box(Modifier.fillMaxWidth().heightIn(min = 24.dp)) {
        if (document != null && status != PreviewStatus.Failed) {
            key(document) {
                val opacity by animateFloatAsState(
                    targetValue = if (status == PreviewStatus.Ready) 1f else 0f,
                    animationSpec = tween(durationMillis = 180),
                    label = "preview reveal",
                )
                PreviewWebView(
                    document = document,
                    loadImage = loadImage,
                    onOpen = onOpen,
                    onReady = { if (status == PreviewStatus.Loading) status = PreviewStatus.Ready },
                    onError = { status = PreviewStatus.Failed },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp)
                        .graphicsLayer { alpha = opacity },
                )
            }
        }

        AnimatedVisibility(
            visible = showLoading && status == PreviewStatus.Loading,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = colors.surfaceContainer,
            ) {
                LoadingStatus(R.string.loading_preview, Modifier.padding(horizontal = 14.dp, vertical = 16.dp))
            }
        }

        if (status == PreviewStatus.Failed) {
            Text(stringResource(R.string.error_preview), color = colors.onSurfaceVariant)
        }
    }
}

private enum class PreviewStatus { Loading, Ready, Failed }

@Composable
private fun PreviewWebView(
    document: String,
    loadImage: PreviewImageLoader,
    onOpen: (String) -> Unit,
    onReady: () -> Unit,
    onError: () -> Unit,
    modifier: Modifier,
) {
    val zoom = (LocalDensity.current.fontScale * 100).roundToInt().coerceAtLeast(1)
    val open by rememberUpdatedState(onOpen)
    val fetchImage by rememberUpdatedState(loadImage)
    val ready by rememberUpdatedState(onReady)
    val error by rememberUpdatedState(onError)
    val imageRequests = remember { SupervisorJob() }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                setOnTouchListener(PreviewDragListener(ViewConfiguration.get(context).scaledTouchSlop / 2f))

                settings.apply {
                    javaScriptEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    textZoom = zoom
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)

                webViewClient = object : WebViewClient() {
                    private var contentReady = false

                    override fun onPageCommitVisible(view: WebView, url: String) {
                        showContent()
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        if (!contentReady) {
                            view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) = showContent()
                            })
                        }
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                        if (request.isForMainFrame) error()
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        error()
                        return true
                    }

                    private fun showContent() {
                        if (contentReady) return
                        contentReady = true
                        ready()
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        if (request.isForMainFrame || request.method != "GET" || request.url.scheme != "https") {
                            return null
                        }

                        val image = try {
                            runBlocking(imageRequests) { fetchImage(request.url.toString()) }
                        } catch (_: CancellationException) {
                            null
                        }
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
            imageRequests.cancel()
            view.stopLoading()
            view.destroy()
        },
    )
}

private class PreviewDragListener(private val slop: Float) : View.OnTouchListener {
    private var startX = 0f
    private var startY = 0f
    private var directionDecided = false

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.rawX
                startY = event.rawY
                directionDecided = false
            }
            MotionEvent.ACTION_MOVE -> if (!directionDecided) {
                val dx = abs(event.rawX - startX)
                val dy = abs(event.rawY - startY)
                if (maxOf(dx, dy) >= slop) {
                    directionDecided = true
                    // claim sideways drags before the surrounding page reaches its scroll threshold
                    if (dx > dy * 0.85f) view.parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return false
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
        .preview-actions {
          display: flex;
          flex-wrap: wrap;
          justify-content: center;
          align-items: center;
          gap: 0.55em;
          margin: 0 0 1.15em;
        }
        .preview-button {
          display: block;
          width: fit-content;
          max-width: 100%;
          box-sizing: border-box;
          margin-inline: auto;
          padding: 0.55em 0.8em;
          border-radius: 8px;
          color: ${colors.onPrimary.css()};
          background: ${colors.primary.css()};
          text-align: center;
          font-weight: 600;
          text-decoration: none;
        }
        .preview-actions > .preview-button { min-inline-size: min(100%, 10em); margin: 0; }
        strong, b { font-weight: 700; }
        img { display: inline-block; max-width: 100%; height: auto; border-radius: 6px; vertical-align: middle; }
        p.preview-image-row { line-height: 0; margin-bottom: 0; }
        figcaption, caption { color: ${colors.onSurfaceVariant.css()}; font-size: 0.9em; }
        blockquote { padding: 0.2em 0.85em; border-inline-start: 3px solid ${colors.outline.css()}; }
        blockquote > :last-child, td > :last-child, th > :last-child { margin-bottom: 0; }
        pre, code, kbd, samp { font-family: ui-monospace, monospace; }
        pre, code, kbd { background: ${colors.surfaceContainer.css()}; border-radius: 6px; }
        code, kbd { padding: 0.12em 0.28em; }
        pre { padding: 0.8em; }
        pre code { padding: 0; }
        hr { border: 0; border-top: 1px solid ${colors.outlineVariant.css()}; margin: 1em 0; }
        pre, .table-scroll {
          max-width: 100%;
          overflow-x: auto;
          overflow-y: hidden;
          overscroll-behavior-x: contain;
        }
        .table-scroll { touch-action: pan-x; }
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
