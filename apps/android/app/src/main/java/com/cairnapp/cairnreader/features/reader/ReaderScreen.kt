package com.cairnapp.cairnreader.features.reader

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.services.Connectivity

@Composable
fun ReaderScreen(
    article: Article, session: UserSession, connectivity: Connectivity, nextArticle: ((String) -> Article?)?,
    onBack: () -> Unit,
) {
    Text(article.title)
}
