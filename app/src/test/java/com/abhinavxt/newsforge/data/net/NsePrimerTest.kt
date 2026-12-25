package com.abhinavxt.newsforge.data.net

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NsePrimerTest {
    private val ok = FetchResult.Success(byteArrayOf(1), CacheValidators(null, null))
    private val refused = FetchResult.Failure(401, "no")
    private var primes = 0
    private var asks = 0
    private val primer = NsePrimer { primes++; yield() }

    @Test
    fun `primes once, then asks plainly`() = runBlocking {
        repeat(3) { primer.fetch { asks++; ok } }
        assertEquals(1, primes)
        assertEquals(3, asks)
    }

    @Test
    fun `refusals together prime once and each asks again`() = runBlocking {
        primer.fetch { ok }
        var stale = true
        val answers = List(5) {
            async {
                primer.fetch {
                    asks++
                    val answer = if (stale && primes < 2) refused else ok
                    yield()
                    answer
                }
            }
        }.awaitAll()
        stale = false
        assertEquals(2, primes)
        assertEquals(10, asks)
        assertTrue(answers.all { it == ok })
    }

    @Test
    fun `no answer is not waited for twice, and the next request primes first`() = runBlocking {
        val none = FetchResult.Failure(-1, "timeout")
        assertEquals(none, primer.fetch { asks++; none })
        assertEquals(1, primes)
        assertEquals(1, asks)
        assertEquals(ok, primer.fetch { asks++; ok })
        primer.fetch { asks++; ok }
        assertEquals(2, primes)
        assertEquals(3, asks)
    }

    @Test
    fun `a second refusal is the answer`() = runBlocking {
        assertEquals(refused, primer.fetch { asks++; refused })
        assertEquals(2, asks)
    }
}
