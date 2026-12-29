package com.abhinavxt.newsforge.core.tag

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.news.displayKind
import com.abhinavxt.newsforge.core.news.story
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class HeadlineKindTest {

    private fun of(title: String, hint: Category? = null, named: Boolean = true) = HeadlineKind.of(title, hint, named)

    private fun rule(kind: Category, title: String, nearMiss: String) {
        assertEquals(title, kind, of(title))
        assertNotEquals(nearMiss, kind, of(nearMiss))
    }

    @Test
    fun `an officer leaving is Management`() =
        rule(Category.MANAGEMENT, "Acme CFO and finance head quits", "Acme CEO says company exits China business")

    @Test
    fun `an interim officer is Management`() =
        rule(Category.MANAGEMENT, "Acme names interim CFO", "Acme declares interim payout")

    @Test
    fun `a bigger stake is a deal`() =
        rule(Category.MERGER, "SMFG may raise its stake in Acme", "Acme raises the stakes in price fight")

    @Test
    fun `a control bid and a share swap are deals`() {
        rule(Category.MERGER, "SMBC readies control bid for Acme", "Acme bids to control costs")
        rule(Category.MERGER, "Acme completes share swap with Beta", "Acme shares swing")
        rule(Category.MERGER, "Board clears amalgamation of Beta with Acme", "Acme amasses cash")
    }

    @Test
    fun `an insider dealing in shares is a block deal`() {
        rule(Category.BLOCK_DEAL, "Acme chairman buys 2 lakh shares", "Acme chairman says shoppers buy less")
        rule(Category.BLOCK_DEAL, "Fund's stake rises to 7% in Acme", "Stakes rise for Acme")
        rule(Category.BLOCK_DEAL, "Acme holders in inter-se transfer", "Acme intersects two highways")
        rule(Category.BLOCK_DEAL, "Holding firm pledges 4 lakh shares of Acme", "Acme pledges support to flood victims")
        rule(Category.BLOCK_DEAL, "Acme reports encumbrance by holders", "Acme cumbersome rules")
        rule(Category.BLOCK_DEAL, "Acme sees block trade", "Acme blocks trade unions")
    }

    @Test
    fun `a buyback without a dividend is a fundraise`() {
        assertEquals(Category.FUNDRAISE, of("Acme buyback at Rs 425; record date Dec 29"))
        assertEquals(Category.DIVIDEND, of("Acme dividend and buyback record date"))
    }

    @Test
    fun `warrants, funds secured and a debut are fundraises`() {
        rule(Category.FUNDRAISE, "Acme to issue convertible warrants", "Court warrants arrest of Acme man")
        rule(Category.FUNDRAISE, "Acme secures $300 million in long-term funds", "Acme secures $300 million project")
        rule(Category.FUNDRAISE, "Acme shares debut at 19% premium", "Acme makes its film debut")
    }

    @Test
    fun `a lowest bidder has won an order`() {
        rule(Category.ORDER_WIN, "Acme emerges lowest bidder for Rs 144 crore project", "Acme bids low")
        rule(Category.ORDER_WIN, "Rs 500 crore order: Acme bags it", "Acme in order: what bags to carry")
    }

    @Test
    fun `a court or tax notice is regulatory when nothing else fits`() {
        rule(Category.REGULATORY, "Acme gets Rs 5 crore GST demand notice", "Acme gains as GST rate falls")
        rule(Category.REGULATORY, "Delhi HC notice to Acme", "Acme food court opens")
        assertEquals(Category.ORDER_WIN, of("Acme wins contract to build High Court complex"))
    }

    @Test
    fun `a promoter adding to a stake is a block deal`() =
        rule(Category.BLOCK_DEAL, "Acme promoter Rao raises stake to 14%", "Acme promoter raises concerns")

    @Test
    fun `a promoter's holding changing hands is a block deal`() {
        rule(Category.BLOCK_DEAL, "Acme promoter holding falls to 20%", "Acme promoter holding stays at 47%")
        rule(Category.BLOCK_DEAL, "Acme promoter transfers 8% stake to family trust", "Acme promoter transfers office to Pune")
    }

    @Test
    fun `an interim officer quoted is not news of the officer`() =
        assertNotEquals(Category.MANAGEMENT, of("Acme orders surge: interim CEO"))

    @Test
    fun `converted warrants are a fundraise and a commodity opening a headline is one`() {
        rule(Category.FUNDRAISE, "Acme converts Rs 25 crore warrants into equity", "Acme converts plant")
        rule(Category.COMMODITY, "Gold, silver rise over 1%", "Acme Gold rises to the occasion")
    }

    @Test
    fun `a court names the company it matters to`() {
        assertEquals(Category.REGULATORY, of("Delhi HC notice to Acme"))
        assertEquals(Category.OTHER, of("High court stays cash scheme", named = false))
    }

    @Test
    fun `broker wordings in quotes or after the call`() {
        rule(Category.PRICE_TARGET, "Buy Acme; target of Rs 610: Broker", "Acme misses target of Rs 610 crore sales")
        rule(Category.PRICE_TARGET, "Broker initiates 'Buy' on Acme", "Acme initiates buyer outreach")
    }

    @Test
    fun `debt allotted and draft papers are fundraises`() {
        rule(Category.FUNDRAISE, "Acme allots Rs 788 crore NCDs", "Acme allots 40 flats")
        rule(Category.FUNDRAISE, "Acme files draft papers", "Acme files patent papers")
    }

    @Test
    fun `supply under a sum of order and a chosen consortium are order wins`() {
        rule(Category.ORDER_WIN, "Acme to supply buses under Rs 800 crore order", "Acme to supply power in order to cut costs")
        rule(Category.ORDER_WIN, "Acme-led consortium selected for jet programme", "Acme consortium dissolved")
    }

    @Test
    fun `a tax order with a demand and a search by the Directorate are regulatory`() {
        rule(Category.REGULATORY, "Acme gets tax order with demand for Rs 1 crore", "Acme gets tax refund")
        rule(Category.REGULATORY, "ED attaches Acme properties", "Acme ed tech attaches app")
    }

    @Test
    fun `oil prices and foreign shares`() {
        rule(Category.COMMODITY, "Oil prices fall 3%", "Acme oil fuels growth")
        rule(Category.GLOBAL, "US stocks end higher", "Acme buys back its shares")
    }

    @Test
    fun `a foreign index is global`() = rule(Category.GLOBAL, "Nikkei ends lower", "Daxa Shah joins Acme")

    @Test
    fun `a quarter with its year is results`() =
        rule(Category.RESULTS, "Acme Q2FY27 preview of margins", "Acme FAQ2 on margins")

    @Test
    fun `a target set in rupees is a broker's`() =
        rule(Category.PRICE_TARGET, "CLSA bets on Acme; sets ₹525 target", "Acme sets ₹525 crore sales target")

    @Test
    fun `a subsidiary is not a subsidy, and a metal in a name is no commodity`() {
        assertEquals(Category.OTHER, of("Acme to invest in US subsidiaries"))
        assertEquals(Category.OTHER, of("Vedanta Aluminium opens a school"))
        assertEquals(Category.COMMODITY, of("Vedanta Aluminium gains as aluminium prices climb"))
        assertEquals(Category.COMMODITY, of("Copper hits a record", named = false))
    }

    @Test
    fun `a feed's kind stands only when the headline bears it out`() {
        assertEquals(Category.OTHER, of("Company holds investor day", Category.ORDER_WIN))
        assertEquals(Category.ORDER_WIN, of("Acme gets two orders for buses", Category.ORDER_WIN))
        assertEquals(Category.RESULTS, of("Acme results today", Category.RESULTS))
        assertEquals(Category.OTHER, of("Acme share price today", Category.RESULTS))
        assertEquals(Category.POLICY, of("Secretary addresses gathering", Category.POLICY, named = false))
        assertEquals(Category.OTHER, of("Acme partners a boxing body", Category.POLICY))
    }

    @Test
    fun `a joint venture formed or paid into is a deal`() {
        rule(Category.MERGER, "Acme arm Beta Belgium forms JV with Gamma", "Acme JV explained")
        rule(Category.MERGER, "Acme signs joint venture with Gamma", "Acme CEO signs off on joint venture risks report: no")
        rule(Category.MERGER, "Acme and Beta infuse Rs 200 crore into reinsurance joint venture", "Acme venture capital day")
        rule(Category.MERGER, "Acme shares jump on Rs 150 crore Beta JV deal", "Acme JV bags road work")
    }

    @Test
    fun `money put into a company is a deal, capital spending is not`() {
        rule(Category.MERGER, "Acme to invest ₹284 crore in US and German subsidiaries", "Acme to invest Rs 1,000 crore in its Pune plant")
        rule(Category.MERGER, "Beta to invest $1.25 billion in Acme's energy business", "Beta to invest $1.25 billion in defence business")
        rule(Category.MERGER, "Acme invests Rs 350 crore into NBFC arm", "Acme invests Rs 40 crore in its Pune facility")
        rule(Category.MERGER, "Acme invests INR 20,00,000 in Horizon Marketing Services", "Acme invests Rs 5 crore in cloud services")
        rule(Category.MERGER, "Acme consolidates Rs 125 crore investments in 6 companies", "Acme investments in people pay off")
        rule(Category.MERGER, "Acme expands in mobility with investment in WickedRide", "Acme sees investment in Gujarat")
    }

    @Test
    fun `a business sold for a sum and a change of control are deals`() {
        rule(Category.MERGER, "Acme to sell sugar undertaking for ₹395 crore", "Acme to sell more business laptops this year")
        rule(Category.MERGER, "Beta transfers 72% stake and changes control of Acme", "Acme changes control room rules")
    }

    @Test
    fun `a plant closed by an authority is regulatory`() {
        rule(Category.REGULATORY, "Acme plant shut by Puducherry Pollution Control Committee", "Acme shuts plant for maintenance")
        rule(Category.REGULATORY, "Court orders closure of Acme smelter", "Acme orders closure of old branches")
        rule(Category.REGULATORY, "Acme gets closure notice for Pune unit", "Acme notices closure of the quarter")
    }

    @Test
    fun `a licence cancelled or suspended is regulatory`() {
        rule(Category.REGULATORY, "Regulator cancels licences of eight lenders", "Acme cancels licence agreement with Beta")
        rule(Category.REGULATORY, "Acme broking registration suspended", "Acme opens registration for runners")
    }

    @Test
    fun `an injunction, an arbitral award and a fine paid are regulatory`() {
        rule(Category.REGULATORY, "Acme served injunction over trademark", "Acme serves lunch")
        rule(Category.REGULATORY, "Acme wins Rs 7 crore arbitral award", "Acme wins design award")
        rule(Category.REGULATORY, "Acme pays ₹23,600 fine to exchanges", "Acme pays fine tribute")
    }

    @Test
    fun `a pledge-like undertaking and a stake gained are block deals`() {
        rule(Category.BLOCK_DEAL, "Acme holders create Non-Disposal Undertaking", "Acme gives an undertaking to staff")
        rule(Category.BLOCK_DEAL, "Beta gains a direct 4.13% Acme stake", "Acme gains 4% as stakes rise")
    }

    @Test
    fun `an order named by its size, a board left and bonds converted abroad`() {
        rule(Category.ORDER_WIN, "Acme in focus after securing ₹375-crore order", "Acme wins relief from ₹375 crore tax order")
        rule(Category.MANAGEMENT, "Two founders resign from Acme's board", "Acme board to resign itself to losses")
        rule(Category.FUNDRAISE, "Acme gets exchange nod for $699M FCCBs", "Acme redeems FCCBs")
        rule(Category.FUNDRAISE, "Acme board approves ₹10,000 crore fundraise", "Acme funds a raise for staff")
    }

    @Test
    fun `price talk, watch lists, pay and payout sums stay General`() {
        for (title in listOf(
            "Acme shares jump 7%; should you buy?", "Stocks to watch: Acme, Beta, Gamma", "Acme salary hike: 4-6% likely",
            "₹300 on 100 Acme shares: note the date",
        )) assertEquals(title, Category.OTHER, of(title))
    }

    @Test
    fun `the News tab changes nothing on a newly stored row`() {
        val titles = listOf(
            "Acme CFO quits", "Acme buyback record date", "RBI fines Acme", "Acme gets two orders for buses",
            "Acme results today", "Secretary addresses gathering", "Copper hits a record", "Acme holds investor day",
        )
        for (title in titles) for (hint in Category.entries) for (named in listOf(true, false)) {
            val stored = of(title, hint, named)
            val row = story(title, category = stored).copy(named = if (named) listOf("ACME") else emptyList())
            assertEquals("$title $hint $named", stored, displayKind(row))
        }
    }
}
