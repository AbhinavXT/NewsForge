package com.abhinavxt.newsforge.data.db

import android.database.AbstractWindowedCursor
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android hands a long result over a window at a time and runs the query again for each one. Rows deleted in
 * between leave the next window short of the row being asked for, which ended the app.
 */
@RunWith(AndroidJUnit4::class)
class LongReadTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: NewsForgeDatabase

    @Before fun open() {
        context.deleteDatabase(NAME)
        db = Room.databaseBuilder(context, NewsForgeDatabase::class.java, NAME).build()
    }

    @After fun close() {
        db.close()
        context.deleteDatabase(NAME)
    }

    private fun samples(from: Int, count: Int) = List(count) { PriceSampleEntity("SYMBOL${(from + it) % 100 + 100}", (from + it).toLong(), 100.0) }

    /** How many samples fit in one window. */
    private fun window(): Int = db.openHelper.readableDatabase.query("SELECT * FROM price_sample ORDER BY atMillis").use {
        it.moveToFirst()
        (it as AbstractWindowedCursor).window!!.numRows
    }

    @Test fun samplesAreReadWholeWhileOldOnesArePruned() = runBlocking(Dispatchers.IO) {
        val dao = db.priceSampleDao()
        dao.insertAll(samples(0, 60_000))
        val window = window()
        assertTrue("one window held all of it", window < 60_000)
        // Just past one window, so a pruned batch takes away everything the second one would have held.
        dao.pruneOlderThan((60_000 - window - 50).toLong())

        val writer = launch {
            var next = 60_000
            while (isActive) {
                dao.insertAll(samples(next, 100))
                next += 100
                dao.pruneOlderThan((next - window - 50).toLong())
            }
        }
        try {
            repeat(60) { dao.observeSince(0).first() }
        } finally {
            writer.cancel()
        }
    }

    private companion object {
        const val NAME = "long-read-test.db"
    }
}
