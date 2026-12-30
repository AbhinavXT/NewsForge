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

    @Test
    fun `figures of speech, denials, defences and planned stops`() {
        listOf(
            "Acme shares on fire in 2026", "Acme stock on fire at record high", "Acme is on fire in the EV race", "Acme shares catch fire",
            "Acme shares blaze past Rs 100", "Explosion in power demand lifts Acme",
            "Acme denies data breach", "Acme denies reports of a customer data leak", "Acme says no data breach", "Acme data breach claims false: company",
            "Acme partners Beta to stop ransomware", "Acme ties up with Beta to help banks fight cyber fraud", "Acme, Beta sign pact against hackers",
            "Acme to shut down blast furnace", "Acme shuts down blast furnace No. 4 at Port Talbot plant",
            "Acme UPI services down for scheduled maintenance", "Acme shuts refinery for planned maintenance", "Acme to shut plant for annual turnaround",
            "Acme halts production for 10-day maintenance",
        ).forEach { assertFalse(it, IncidentHeadline.matches(it)) }
    }

    @Test
    fun `real trouble worded much like them`() {
        listOf(
            "Acme plant on fire in Pune", "Acme warehouse on fire", "Blaze at Acme factory", "Explosion in Acme data centre",
            "Acme denies role in blast at unit", "Acme denies delay after data breach", "Acme denies hiding data breach", "Acme denies negligence as fire guts factory",
            "Acme denies data breach but confirms outage", "Acme hit by ransomware, partners police",
            "Explosion at Acme blast furnace kills two", "Acme shuts blast furnace after fire at Jamshedpur plant",
            "Fire breaks out at Acme refinery during scheduled maintenance", "Acme shuts refinery for unplanned maintenance",
            "Acme shuts refinery for emergency maintenance", "Acme outage follows botched upgrade", "Acme outage after scheduled maintenance",
            "Acme detects cyber incident, says no impact on operations",
        ).forEach { assertTrue(it, IncidentHeadline.matches(it)) }
    }
}
