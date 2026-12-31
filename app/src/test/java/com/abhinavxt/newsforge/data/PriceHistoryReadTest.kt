package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.data.db.PriceSampleDao
import com.abhinavxt.newsforge.data.db.PriceSampleEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PriceHistoryReadTest {

    private fun history(read: Flow<List<PriceSampleEntity>>) = PriceHistoryRepository(
        object : PriceSampleDao {
            override suspend fun insertAll(samples: List<PriceSampleEntity>) = Unit
            override fun observeSince(since: Long) = read
            override suspend fun pruneOlderThan(cutoff: Long) = 0
        },
        { 1_000L },
    )

    @Test fun `samples are grouped by stock`() = runBlocking {
        val rows = listOf(PriceSampleEntity("BEL", 1, 10.0), PriceSampleEntity("ITC", 1, 20.0), PriceSampleEntity("BEL", 2, 11.0))
        assertEquals(listOf(10.0, 11.0), history(flowOf(rows)).recent().first().getValue("BEL").map { it.price })
    }

    @Test fun `a read that fails is no prices, not an error`() = runBlocking {
        assertEquals(emptyMap<String, Any>(), history(flow { error("Couldn't read row 12149") }).recent().first())
    }
}
