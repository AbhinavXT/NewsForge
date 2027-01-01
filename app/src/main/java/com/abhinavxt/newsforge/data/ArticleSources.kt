package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.assist.ArticleAsk
import com.abhinavxt.newsforge.core.assist.RelatedReports
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.flow.first

/** [RelatedReports.Sources] from what the app already reads: the feed, the reader and the news search. */
class ArticleSources(
    private val news: NewsRepository,
    private val reader: ReaderRepository,
    private val research: ResearchRepository,
    private val directory: SymbolDirectory,
) : RelatedReports.Sources {

    override suspend fun story(link: String): RelatedReports.Story? =
        news.storyForLink(link)?.let { RelatedReports.Story(it.clusterId, it.symbols, news.outletOf(link)) }

    override suspend fun versions(clusterId: String): List<RelatedReports.Version> {
        val summaries = news.clusterTexts(clusterId).associate { it.sourceName to it.summary }
        return news.coverage(clusterId).map {
            RelatedReports.Version(it.sourceName, it.title, it.publishedAt, summaries[it.sourceName], it.link)
        }
    }

    override suspend fun open(link: String): RelatedReports.Opened? =
        (reader.load(link) as? ReaderResult.Ready)?.article?.let { RelatedReports.Opened(it.url, ArticleAsk.body(it)) }

    override suspend fun stories(symbol: String): List<RelatedReports.Report> =
        news.storiesForSymbol(symbol).first().map { it.article }.map {
            RelatedReports.Report(it.sourceName, it.title, it.publishedAt, it.link, storyId = it.clusterId)
        }

    override suspend fun web(symbol: String): List<RelatedReports.Report> {
        val name = directory.search(symbol).firstOrNull { it.symbol == symbol }?.name
        return research.webNews(symbol, name).map { RelatedReports.Report(it.source, it.title, it.publishedAtMillis, it.link) }
    }
}
