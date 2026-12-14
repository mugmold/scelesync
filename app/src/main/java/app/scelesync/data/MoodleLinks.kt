package app.scelesync.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val SCELE_URL = "https://scele.cs.ui.ac.id"
private val SceleOrigin = SCELE_URL.toHttpUrl()

internal fun scelePluginImageUrl(raw: String): HttpUrl? = raw.toHttpUrlOrNull()?.takeIf { url ->
    url.scheme == SceleOrigin.scheme && url.host == SceleOrigin.host && url.port == SceleOrigin.port &&
        url.username.isEmpty() && url.password.isEmpty() && url.encodedPath.startsWith("/pluginfile.php/")
}

internal fun moodleBrowserUrl(raw: String, pageUrl: String): String? {
    val base = pageUrl.toHttpUrlOrNull() ?: return null
    val url = base.resolve(raw.trim()) ?: return null
    if (raw.isBlank() || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.host != base.host) return url.toString()

    val tokenQueryNames = url.queryParameterNames.filter { it.equals("token", true) || it.equals("wstoken", true) }
    val browserUrl = url.newBuilder().scheme("https")

    if (url.pathSegments.firstOrNull() == "tokenpluginfile.php") {
        // use the browser session for downloads instead of a token in the file path
        val fileStart = if (tokenQueryNames.isNotEmpty() && url.pathSegments.getOrNull(1)?.toLongOrNull() != null) 1 else 2
        val filePath = url.encodedPathSegments.drop(fileStart)
        if (url.pathSegments.getOrNull(fileStart)?.toLongOrNull() == null || filePath.size < 2) return null
        browserUrl.encodedPath("/pluginfile.php/${filePath.joinToString("/")}")
        browserUrl.removeAllQueryParameters("file")
    } else if (url.pathSegments.take(2) == listOf("webservice", "pluginfile.php")) {
        browserUrl.encodedPath("/pluginfile.php/${url.encodedPathSegments.drop(2).joinToString("/")}")
    }

    tokenQueryNames.forEach(browserUrl::removeAllQueryParameters)
    return browserUrl.build().toString()
}
