package com.abhinavxt.newsforge.core.notify

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncidentHeadlineTest {

    @Test
    fun `things that happen to a company`() {
        listOf(
            "Acme reports cyber security incident", "Acme flags cyberattack", "Cyber fraud at Acme overseas branch",
            "Acme suffers data breach", "Acme app restored after suspected cyber event", "Acme restores online banking after second outage",
            "Acme services hit by technical glitch", "Acme digital services suspended", "Fire breaks out at Acme refinery",
            "Acme warehouse catches fire", "Blast at Acme unit kills two", "Acme mine rescue enters 12th day",
            "Gas leak at Acme", "Acme plant shut by pollution board", "Acme shuts Pune plant after strike",
            "Acme halts production", "Acme shares fall after cyber incidents",
        ).forEach { assertTrue(it, IncidentHeadline.matches(it)) }
    }

    @Test
    fun `words that only sound like it`() {
        listOf(
            "Acme bags Rs 90 crore cyber security order", "Acme cybersecurity arm wins business", "Acme announces fire sale of assets",
            "Acme CEO under fire over pay", "Acme shares crash 20% in a day", "Acme launches cyber fraud insurance cover",
            "Acme unveils fire safety product", "Stocks to watch: Acme, Beta after cyber incidents", "Banks hit by cyberattack: 7 stocks tumble",
            "Acme to step up cyber vigilance", "Acme fires 200 staff", "Acme plant to open in June",
        ).forEach { assertFalse(it, IncidentHeadline.matches(it)) }
    }
}
