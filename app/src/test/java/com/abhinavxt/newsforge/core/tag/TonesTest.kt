package com.abhinavxt.newsforge.core.tag

import com.abhinavxt.newsforge.core.model.Category
import org.junit.Assert.assertEquals
import org.junit.Test

class TonesTest {

    @Test
    fun readsTheObviousCases() {
        assertEquals(Tone.POSITIVE, Tones.of("Tata Motors shares surge 6% on record sales"))
        assertEquals(Tone.NEGATIVE, Tones.of("Paytm plunges after RBI ban on new customers"))
        assertEquals(Tone.NEUTRAL, Tones.of("HDFC Bank to hold board meeting on Friday"))
    }

    @Test
    fun wholeWordsOnly() {
        // "bank" is not "ban", "against" is not "gain", "overall" is not "rally".
        assertEquals(Tone.NEUTRAL, Tones.of("Bank against overall index"))
    }

    @Test
    fun negationAndCategoryLean() {
        assertEquals(Tone.NEUTRAL, Tones.of("Company says no penalty imposed"))
        assertEquals(Tone.NEGATIVE, Tones.of("SEBI issues order to broker", Category.REGULATORY))
    }
}
