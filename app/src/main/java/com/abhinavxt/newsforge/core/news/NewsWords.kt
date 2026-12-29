package com.abhinavxt.newsforge.core.news

/**
 * The news vocabulary that tells no event apart. Whatever a headline holds beyond it, its company names,
 * amounts and dates is telling: radar, Chennai, a director's name. Words are as [com.abhinavxt.newsforge.core.dedupe.Headline]
 * leaves them, without a plural's "s".
 */
internal object NewsWords {

    /** Words for one thing. */
    val SAME = mapOf("contract" to "order", "ncd" to "bond", "debenture" to "bond", "infra" to "infrastructure", "buse" to "bus", "fd" to "deposit", "evs" to "ev")

    private fun words(line: String) = line.split(' ')

    /** Too common in market copy to count as shared words either. */
    val FILLER = words("share stock price ltd limited company india crore lakh billion million").toSet()

    val GENERAL: Set<String> = buildSet {
        // Getting, saying, planning and raising.
        addAll(words("bag bagged win won secure secured receive received get got clinch clinche awarded award assign give grab land"))
        addAll(words("announce announced report reported say tell told source banker plan planned eye set seek look aim mull consider"))
        addAll(words("approve approved board clear raise raised raising fund tap issue via market re enter return gap hiatus year month week day indian"))
        addAll(words("order deal worth value firm psu navratna maharatna major giant lender detail full key fact did now big its their"))
        addAll(words("appoint appointed name named call called off nse bse"))
        // Stance, compared on its own.
        addAll(words("deny denie denied refute clarify confirm confirmed cancel cancelled scrap scrapped terminate terminated quash quashe"))
        addAll(words("complete completed conclude concluded another second third fresh repeat rule ruled"))
        // Results.
        addAll(words("result profit net loss revenue sale sales income pat ebitda margin earning quarter standalone consolidated"))
        addAll(words("post posted record log show yoy qoq fy ceo cfo md"))
        // Movement, compared on its own.
        addAll(words("rise rose rising gain jump surge climb rally rallie soar zoom advance higher increase hike beat"))
        addAll(words("fall fell falling drop slip slide slid decline slump plunge tank crash lower cut miss missed upgrade downgrade"))
        // What an exchange filing says around its news.
        addAll(words("inform informed exchange intimation disclosure regarding pursuant under regulation normal course business"))
        // How a story is told, not what of: verbs of reporting, degree, time and advice to readers.
        addAll(words("add affect allow await become begin boost bring come continue detect disclose emerge expect explain face feature flag"))
        addAll(words("follow happen help hit impact join keep know lead leave let make mark mean move need offer open pave put reach react"))
        addAll(words("remain respond reveal see send share show spark start stay supply take tumble shed trade trigger turn use watch weigh"))
        addAll(words("ahead almost already also amount around away back behind between both by close current currently despite due during early"))
        addAll(words("each earlier even ever expected far few first finally following further half here high highest huge just last late later"))
        addAll(words("likely long low many massive maximum mega minimum more most near nearly next now off once only other own part past possible"))
        addAll(words("potential pressure previous rapid recent recently several sharp sharply since so some soon still strong such suspected till"))
        addAll(words("through throughout together top total toward towards under until upcoming up very well when where whether which while within"))
        addAll(words("yet morning evening afternoon tomorrow yesterday tonight daily weekly monthly annual hour minute session time date decade"))
        addAll(words("analyst buyer catch customer data driver driving focus history insight investor level list look matter news opportunity"))
        addAll(words("outlook people performance point question reader reason rest situation sources spotlight step story thing tip trader update"))
        addAll(words("view way bankers official spokesperson statement filing counter scrip trading intraday sentiment peer"))
        addAll(words("average good great better best bad worse worst small large larger largest major minor key main multiple various"))
        addAll(words("do does done doe going gone hold buy sell should them they their there our we he she his her us any every per than"))
    }

    /** Whether [word], or what it is an inflection of, tells no event apart: bagging, tumbled, investors. */
    fun isGeneral(word: String): Boolean = word in GENERAL || roots(word).any { it in GENERAL }

    private fun roots(word: String): List<String> {
        val end = listOf("ing", "ed", "es", "s", "d").filter { word.endsWith(it) && word.length - it.length >= 3 }
        return end.flatMap {
            val stem = word.dropLast(it.length)
            listOf(stem, stem + "e", if (stem[stem.length - 1] == stem[stem.length - 2]) stem.dropLast(1) else stem)
        }
    }

    /** Where a thing can happen. Two stories naming different ones tell of different events. */
    val PLACES = words(
        "agartala agra ahmedabad amaravati amritsar aurangabad bangalore bengaluru bhopal bhubaneswar chandigarh chennai coimbatore cuttack " +
            "dehradun delhi dhanbad faridabad gandhinagar gangtok ghaziabad goa gurgaon gurugram guwahati gwalior hyderabad imphal indore " +
            "jabalpur jaipur jalandhar jammu jamnagar jamshedpur jodhpur kanpur kochi kolkata kota kozhikode lucknow ludhiana madurai " +
            "mangaluru meerut mumbai mysuru nagpur nashik noida panaji patna prayagraj puducherry pune raipur rajkot ranchi rourkela " +
            "shimla siliguri srinagar surat thane thiruvananthapuram tiruchirappalli udaipur vadodara varanasi vijayawada visakhapatnam vizag " +
            "andhra arunachal assam bihar chhattisgarh gujarat haryana himachal jharkhand karnataka kashmir kerala ladakh maharashtra manipur " +
            "meghalaya mizoram nagaland odisha punjab rajasthan sikkim telangana tripura uttarakhand bengal nadu " +
            "africa america argentina australia bangladesh belgium brazil britain canada chile china denmark dubai egypt europe finland " +
            "france germany indonesia iran iraq israel italy japan kenya kuwait malaysia mexico mozambique nepal netherlands nigeria norway " +
            "oman philippine poland qatar russia saudi singapore spain sweden switzerland taiwan thailand turkey uae uk ukraine usa vietnam",
    ).toSet()

    /** Those who approve, rate, fine or judge. A story of one and a story of another are two. */
    val AUTHORITIES = words(
        "rbi sebi cci irdai pfrda trai dgca usfda fda cdsco epa fssai nclt nclat sat cbi ed gst cbdt cbic itat nhrc ngt dpiit " +
            "icra crisil care fitch moody brickwork infomeric acuite",
    ).toSet()
}
