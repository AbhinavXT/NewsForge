package com.abhinavxt.newsforge.core.tag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IndustrySectorsTest {

    private fun check(expected: Sector, vararg names: String) =
        names.forEach { assertEquals(it, expected, IndustrySectors.sectorOf(it)) }

    @Test
    fun industriesMapToTheAppsSectors() {
        check(Sector.BANKING, "Public Sector Bank", "Private Sector Bank", "Banks")
        check(Sector.NBFC, "Non Banking Financial Company (NBFC)", "Housing Finance Company", "Depositories, Clearing Houses and Other Intermediaries", "Holding Company")
        check(Sector.INSURANCE, "Life Insurance", "General Insurance")
        check(Sector.IT, "Computers - Software & Consulting", "IT Enabled Services", "IT - Software", "Software Products")
        check(Sector.PHARMA, "Pharmaceuticals", "Pharmaceuticals & Biotechnology", "Biotechnology")
        check(Sector.HEALTHCARE, "Hospital", "Healthcare Services", "Medical Equipment & Supplies")
        check(Sector.AUTO, "Passenger Cars & Utility Vehicles", "2/3 Wheelers", "Auto Components & Equipments", "Tyres & Rubber Products")
        check(Sector.METALS, "Iron & Steel", "Aluminium", "Coal", "Diversified Metals")
        check(Sector.OIL_GAS, "Refineries & Marketing", "Oil Exploration & Production", "Gas Transmission/Marketing", "LPG/CNG/PNG/LNG Supplier")
        check(Sector.POWER, "Power Generation", "Integrated Power Utilities")
        check(Sector.CEMENT, "Cement & Cement Products")
        check(Sector.FMCG, "Diversified FMCG", "Fast Moving Consumer Goods", "Edible Oil", "Tea & Coffee", "Household Products")
        check(Sector.REALTY, "Residential, Commercial Projects", "Realty")
        check(Sector.TELECOM, "Telecom - Cellular & Fixed line services", "Telecom - Infrastructure")
        check(Sector.INFRA, "Civil Construction", "Construction", "Port & Port services")
        check(Sector.DEFENCE, "Aerospace & Defense", "Ship Building & Allied Services")
        check(Sector.CHEMICALS, "Petrochemicals", "Specialty Chemicals", "Paints", "Industrial Gases")
        check(Sector.CAPITAL_GOODS, "Heavy Electrical Equipment", "Compressors, Pumps & Diesel Engines", "Construction Vehicles", "Cables - Electricals")
        check(Sector.CONSUMER, "Household Appliances", "Gems, Jewellery And Watches", "Diversified Retail", "Hotels & Resorts")
    }

    @Test
    fun sectorLevelAndOddIndustriesHaveAHome() {
        check(Sector.CEMENT, "Construction Materials", "Other Construction Materials")
        check(Sector.IT, "Information Technology")
        check(Sector.CAPITAL_GOODS, "Electronic Components", "Plastic Products - Industrial", "Packaging")
        check(Sector.CONSUMER, "Paper & Paper Products")
    }

    @Test
    fun unknownIsNotForcedIntoASector() {
        listOf("Media & Entertainment", "Logistics Solution Provider", "Diversified", "Airline", "", null)
            .forEach { assertNull(it, IndustrySectors.sectorOf(it)) }
    }

    @Test
    fun theBroadIndustryAnswersOnlyWhenTheIndustryCannot() {
        assertEquals(Sector.CHEMICALS, IndustrySectors.sectorOf("Carbon Black", "Industrial Products"))
        assertEquals(Sector.IT, IndustrySectors.sectorOf("Something new", "IT - Services"))
        assertEquals(Sector.IT, IndustrySectors.sectorOf(null, "IT - Services"))
    }
}
