package com.abhinavxt.newsforge.core.news

/**
 * The news vocabulary that tells no event apart. Whatever a headline holds beyond it, its company names,
 * amounts and dates is telling: radar, Chennai, a director's name. Words are as [com.abhinavxt.newsforge.core.dedupe.Headline]
 * leaves them, without a plural's "s".
 */
internal object NewsWords {

    /** Words for one thing. */
    val SAME = mapOf("contract" to "order", "ncd" to "bond", "debenture" to "bond", "infra" to "infrastructure")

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
    }
}
