package com.cairnapp.cairnreader.features.articlelist

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.relativeDayLabel
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * One article as a list row: title, details line, optional pending note, thumbnail. The title is bold
 * and in the text colour while unread, muted once started, and muted and regular weight once read.
 */
@Composable
fun ArticleRow(
    article: Article,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** A Save to Reads is still queued. */
    pending: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    ListItem(
        onClick = onClick,
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        // Square in every state: the colour behind a swipe would show at rounded corners.
        shapes = RectangleShape.let { ListItemDefaults.shapes(it, it, it, it, it, it) },
        supportingContent = {
            Column {
                Text(
                    ArticleRow.details(article),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (pending) {
                    Text(
                        stringResource(R.string.pending_save),
                        color = CairnTheme.colors.info,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        trailingContent = article.imageUrl?.ifBlank { null }?.let { url ->
            {
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(CairnTheme.colors.hover),
                    contentScale = ContentScale.Crop,
                )
            }
        },
    ) {
        Text(
            article.title,
            color = if (article.isRead || article.isPartiallyRead) colors.onSurfaceVariant else colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.run { if (article.isRead) bodyLarge else titleMedium },
        )
    }
}

object ArticleRow {
    /**
     * "Author · 3 days ago · 5 min": the author (else the URL's domain), the published date and the
     * reading time, each left out when unknown.
     */
    fun details(article: Article, now: Instant = Clock.System.now()): String {
        val source = article.author?.ifEmpty { null } ?: domain(article.url)
        val date = article.publishedDate?.relativeDayLabel(now)
        val readingTime = article.readingTime?.let { "$it min" }
        return listOfNotNull(source, date, readingTime).joinToString(" · ")
    }

    /** The URL's host without a leading "www."; null when it has none. */
    fun domain(url: String): String? = url.toUri().host?.ifEmpty { null }?.removePrefix("www.")
}
