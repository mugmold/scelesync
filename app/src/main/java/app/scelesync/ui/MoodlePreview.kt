package app.scelesync.ui

import android.content.Context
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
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
        createBitmap(256, 1).apply {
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
    val resources = LocalResources.current
    var preview by remember(html, pageUrl, allowProfileLinks, resources) { mutableStateOf<PreviewContent?>(null) }
    LaunchedEffect(html, pageUrl, allowProfileLinks, resources) {
        val body = withContext(Dispatchers.Default) { moodlePreviewBody(html, pageUrl, allowProfileLinks) }
        val template = if (body.isBlank()) "" else withContext(Dispatchers.IO) { PreviewTemplate.load(resources) }
        preview = PreviewContent(body, template)
    }
    val content = preview
    if (content?.body?.isBlank() == true) return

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
            PreviewGestureWebView(context).apply {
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

private class PreviewGestureWebView(context: Context) : WebView(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop / 2f
    private var startX = 0f
    private var startY = 0f
    private var directionDecided = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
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
                    if (dx > dy * 0.85f) parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.dispatchTouchEvent(event)
    }
}
