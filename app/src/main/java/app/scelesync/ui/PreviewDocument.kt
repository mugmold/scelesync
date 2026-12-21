package app.scelesync.ui

import android.content.res.Resources
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.scelesync.R

internal data class PreviewContent(val body: String, val template: String)

internal object PreviewTemplate {
    @Volatile private var cached: String? = null

    fun load(resources: Resources): String = cached ?: synchronized(this) {
        cached ?: resources.openRawResource(R.raw.moodle_preview).bufferedReader().use { it.readText() }
            .also { cached = it }
    }
}

internal fun previewDocument(content: PreviewContent, colors: ColorScheme): String {
    val theme = listOf(
        "--on-surface: ${colors.onSurface.css()};",
        "--primary: ${colors.primary.css()};",
        "--on-primary: ${colors.onPrimary.css()};",
        "--on-surface-variant: ${colors.onSurfaceVariant.css()};",
        "--outline: ${colors.outline.css()};",
        "--surface-container: ${colors.surfaceContainer.css()};",
        "--outline-variant: ${colors.outlineVariant.css()};",
    ).joinToString(" ")
    return content.template
        .replace("/* theme-colors */", theme)
        .replace("<!-- preview-body -->", content.body)
}

private fun Color.css(): String = "#${toArgb().toUInt().toString(16).padStart(8, '0').takeLast(6)}"
