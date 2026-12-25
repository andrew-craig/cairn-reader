package com.cairnapp.cairnreader.features.reader

import android.content.res.AssetManager
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.net.toUri
import com.cairnapp.cairnreader.app.CairnColors
import com.cairnapp.cairnreader.features.articlelist.ArticleRow
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.relativeDayLabel
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The reader's page: the iOS app's `reader.html` and `reader.css` with the article's header and
 * `cleaned_html` filled in. The theme's colour tokens are written as CSS variables, so the page has
 * no colour of its own; the base size is the body text at the user's font size. Unlike iOS, only the
 * current theme is written: a WebView on Android 10 to 12 never matches `prefers-color-scheme: dark`.
 */
object ReaderTemplate {
    /** The page for [article]. [baseSize] is the body text size in CSS pixels (dp). */
    fun html(
        assets: AssetManager,
        article: Article,
        baseSize: Float,
        colors: CairnColors,
        now: Instant = Clock.System.now(),
    ): String {
        val variables = ":root { --base-size: ${baseSize}px; ${colorVariables(colors)} }"
        val title = escape(article.title)
        val body = article.content ?: article.description?.let { "<p>${escape(it)}</p>" } ?: ""
        return assets.open("reader.html").bufferedReader().use { it.readText() }
            .replace("{{variables}}", variables)
            .replace(
                "{{title}}",
                if (webURL(article.url) != null) "<a href=\"${escape(article.url)}\">$title</a>" else title,
            )
            .replace("{{byline}}", escape(byline(article, now)))
            .replace("{{body}}", body)
    }

    /**
     * "Author | 1 week ago | 5 min read": the author (else the domain; "Email" for an email without
     * one), the published date (not the date added) and the reading time, each left out when unknown.
     */
    fun byline(article: Article, now: Instant = Clock.System.now()): String {
        val source = article.author?.takeIf { it.isNotEmpty() }
            ?: if (article.url.startsWith("email://")) "Email" else ArticleRow.domain(article.url)
        val date = article.publishedDate?.relativeDayLabel(now)
        val readingTime = article.readingTime?.let { "$it min read" }
        return listOfNotNull(source, date, readingTime).joinToString(" | ")
    }

    /** [string] as an http(s) URL, else null. */
    fun webURL(string: String): Uri? =
        string.toUri().takeIf { (it.scheme == "https" || it.scheme == "http") && !it.host.isNullOrEmpty() }

    /** [string] as a link the reader offers to open: http(s), `mailto:` or `tel:`; else null. */
    fun linkURL(string: String): Uri? =
        webURL(string) ?: string.toUri().takeIf { isAddress(it) && it.schemeSpecificPart.isNotEmpty() }

    /** A mail address or phone number, not a page. */
    fun isAddress(url: Uri): Boolean = url.scheme == "mailto" || url.scheme == "tel"

    /** The tokens the stylesheet uses, by CSS variable name. */
    private fun colorVariables(colors: CairnColors): String = listOf(
        "text" to colors.text, "text-secondary" to colors.textSecondary, "primary" to colors.primary,
        "border" to colors.border, "card" to colors.card, "background" to colors.background,
    ).joinToString(" ") { (name, color) -> "--$name: ${hex(color)};" }

    /** '#RRGGBBAA'. */
    private fun hex(color: Color): String {
        val argb = color.toArgb()
        return "#%06X%02X".format(argb and 0xFFFFFF, argb ushr 24)
    }

    private fun escape(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        // So no escaped text can contain a later placeholder; the body goes in last.
        .replace("{", "&#123;")
}
