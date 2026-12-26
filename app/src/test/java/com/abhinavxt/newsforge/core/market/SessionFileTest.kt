package com.abhinavxt.newsforge.core.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The fixtures are lines cut from NSE's files of 2 and 5 January 2026; ORIENTTECH's 1:10 bonus was ex on the 5th. */
class SessionFileTest {

    private fun csv(day: LocalDate) = javaClass.getResource("/nse/session_$day.csv")!!.readText()
    private val before = LocalDate.of(2026, 1, 2)
    private val ex = LocalDate.of(2026, 1, 5)
    private fun file(day: LocalDate) = SessionFile.parse(csv(day), day)!!
    private fun row(day: LocalDate, symbol: String) = file(day).rows.single { it.symbol == symbol }

    @Test fun `only EQ and BE are kept, ETFs among them`() {
        val rows = file(before).rows
        assertEquals(setOf("EQ", "BE"), rows.map { it.series }.toSet())
        assertEquals(13, rows.size)
        assertTrue(rows.any { it.symbol == "NIFTYBEES" })
    }

    @Test fun `the official close and the figures as traded, also over a bonus`() {
        assertEquals(SessionRow("ORIENTTECH", "EQ", 433.70, 482.80, 430.70, 447.60, 40741166.0, 2408655.0, 5.91, 433.70), row(before, "ORIENTTECH"))
        assertEquals(447.60, row(ex, "ORIENTTECH").previousClose, 0.0)
        assertEquals(440.90, row(ex, "ORIENTTECH").close, 0.0)
    }

    @Test fun `a BE row has prices and no delivery`() {
        assertTrue(row(before, "ABAN").delivered.isNaN())
        assertEquals(19.86, row(before, "ABAN").close, 0.0)
        assertNull(file(before).delivery()["ABAN"])
    }

    @Test fun `the trimmed form reads back the same`() {
        val file = file(before)
        val back = SessionFile.read(file.write())!!
        assertEquals(before, back.day)
        assertEquals(file.rows, back.rows)
        assertNull(SessionFile.read("cut"))
        assertNull(SessionFile.read("$before\n"))
    }

    @Test fun `the EQ row wins when a stock has both, in either order`() {
        val head = "SYMBOL,SERIES,CLOSE_PRICE,PREV_CLOSE\n"
        for (lines in listOf("X,EQ,10,9\nX,BE,20,19\n", "X,BE,20,19\nX,EQ,10,9\n")) {
            assertEquals("EQ", SessionFile.parse(head + lines, before)!!.rows.single().series)
        }
    }

    @Test fun `another day's file, a file with no usable row and a page are not sessions`() {
        assertNull(SessionFile.parse(csv(before), ex))
        assertNull(SessionFile.parse(csv(before).lines().first(), before))
        assertNull(SessionFile.parse("<html><body>Not found</body></html>", before))
        val head = csv(before).lines().first()
        assertNull(SessionFile.parse("$head\nX, EQ, 02-Jan-2026, -, 1, 1, 1, 1, -, 1, 1, 1, 1, 1, 1\nshort,line", before))
    }

    @Test fun `a bad row is skipped and the rest are read`() {
        val lines = csv(before).lines()
        val bad = lines[0] + "\nBAD, EQ, 02-Jan-2026, -\n" + lines.drop(1).joinToString("\n")
        assertEquals(file(before).rows, SessionFile.parse(bad, before)!!.rows)
    }

    @Test fun `a file follows another when nearly all its previous closes are the other's closes`() {
        fun file(stocks: Int, moved: Int = 0) = SessionFile(ex, (0 until stocks).map { SessionRow("S$it", "EQ", 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, if (it < moved) 60.0 else 50.0 + it) })
        fun older(stocks: Int) = SessionFile(before, (0 until stocks).map { SessionRow("S$it", "EQ", 1.0, 1.0, 1.0, 50.0 + it, 1.0, 1.0, 1.0, 1.0) })
        assertEquals(true, file(200, moved = 15).follows(older(210)))
        assertEquals(false, file(200, moved = 60).follows(older(200)))
        assertNull("too few to say", file(200).follows(older(99)))
    }
}
