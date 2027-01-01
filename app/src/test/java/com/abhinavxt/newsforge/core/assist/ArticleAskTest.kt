package com.abhinavxt.newsforge.core.assist

import com.abhinavxt.newsforge.core.reader.ReaderArticle
import com.abhinavxt.newsforge.core.reader.ReaderBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleAskTest {
    private fun article(vararg blocks: ReaderBlock, site: String? = "Mint", byline: String? = "A Writer") =
        ReaderArticle("https://example.com/a", "Results beat estimates", site, byline, blocks.toList())

    // 2027-01-01 09:00 UTC
    private val published = 1_798_794_000_000L

    @Test fun writesTheArticleInReadingOrderWithItsMarks() {
        val data = ArticleAsk.data(
            article(
                ReaderBlock.Paragraph("First."),
                ReaderBlock.Heading("Margins"),
                ReaderBlock.Quote("We are confident."),
                ReaderBlock.ListItem("Revenue up", "•"),
                ReaderBlock.ListItem("Profit up", "2."),
                ReaderBlock.Image("https://example.com/i.jpg", "The plant"),
                ReaderBlock.Image("https://example.com/j.jpg"),
            ),
            published,
        )
        assertFalse(data.cut)
        assertEquals(
            "# The article\nTitle: Results beat estimates\nSite: Mint\nByline: A Writer\nPublished: 1 Jan 2027, 14:30 IST" +
                "\n\nFirst.\n\n## Margins\n\n> We are confident.\n\n• Revenue up\n\n2. Profit up\n\n[Image: The plant]",
            data.text,
        )
    }

    @Test fun leavesOutWhatIsNotKnown() {
        val data = ArticleAsk.data(article(ReaderBlock.Paragraph("Body."), site = null, byline = " "))
        assertEquals("# The article\nTitle: Results beat estimates\n\nBody.", data.text)
    }

    @Test fun cutsALongArticleBetweenBlocks() {
        val blocks = (1..100).map { ReaderBlock.Paragraph("Paragraph $it " + "x".repeat(80) + " end$it") }
        val data = ArticleAsk.data(article(*blocks.toTypedArray()), limit = 2_000)
        assertTrue(data.cut)
        assertTrue(data.text.length <= 2_000)
        assertTrue(data.text.contains("The rest was cut"))
        val kept = data.text.substringBefore("\n\n[The article is longer").split("\n\n").drop(1)
        assertTrue(kept.isNotEmpty())
        assertEquals(blocks.take(kept.size).map { it.text }, kept)
    }

    @Test fun anArticleExactlyAtTheLimitIsWhole() {
        val article = article(ReaderBlock.Paragraph("Body."))
        val length = ArticleAsk.data(article).text.length
        assertFalse(ArticleAsk.data(article, limit = length).cut)
        assertTrue(ArticleAsk.data(article, limit = length - 1).cut)
    }

    @Test fun givesTheStartOfABlockTooBigToEverFit() {
        val huge = ReaderBlock.Paragraph("word ".repeat(30_000).trim())
        for (blocks in listOf(listOf(huge), listOf(ReaderBlock.Heading("Intro"), huge, ReaderBlock.Paragraph("After.")))) {
            val data = ArticleAsk.data(article(*blocks.toTypedArray()))
            assertTrue(data.cut)
            assertTrue(data.text.length in (ArticleAsk.MAX_CHARS - 10)..ArticleAsk.MAX_CHARS)
            assertTrue(data.text.contains("word word\n\n[The article is longer"))
            assertFalse(data.text.contains("After."))
        }
    }

    @Test fun aChatCarriesOnOnlyWithTheSameService() {
        val turns = listOf("q", "a")
        assertEquals(turns, ArticleAsk.carried(turns, "GEMINI", "GEMINI"))
        assertEquals(emptyList<String>(), ArticleAsk.carried(turns, "GEMINI", "CLAUDE"))
        assertEquals(emptyList<String>(), ArticleAsk.carried(turns, null, "CLAUDE"))
    }
}
