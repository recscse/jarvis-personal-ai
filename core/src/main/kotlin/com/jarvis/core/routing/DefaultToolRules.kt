package com.jarvis.core.routing

/**
 * Baseline phrasing rules for the Batch A phone-information tools in English, Hindi and Hinglish.
 *
 * Patterns run against [normalizeUtterance] output after filler stripping, so they contain no punctuation or
 * apostrophes ("what's" → "whats"). They are deliberately narrow: an utterance that does not match exactly goes to the
 * conversation model, which is the safe default. Extend by adding phrasings, never by loosening to substring matches.
 */
object DefaultToolRules {
    fun v1(): List<ToolRule> = listOf(time(), date(), battery(), storage(), network(), nextAlarm(), todayEvents())

    private fun rule(name: String, vararg patterns: String, args: (String) -> Map<String, String> = { emptyMap() }) =
        ToolRule(name, patterns.map { Regex(it) }, args)

    private fun time() = rule(
        "get_time",
        "(whats|what is) the (current )?time( now| right now)?",
        "what time is it( now| right now)?",
        "(the )?(current )?time( now)?",
        "(abhi )?(time|samay) (kya|kitna) (hua|hai|ho gaya)( hai)?",
        "(abhi )?kitne baje (hai|hain|hue)( abhi)?",
        "(अभी )?(समय|टाइम) क्या (हुआ|है)( है)?",
        "(अभी )?कितने बजे (हैं|है|हुए)( हैं)?"
    )

    private fun date() = rule(
        "get_date",
        "(whats|what is) (the date|todays date|the date today)( today)?",
        "what day is (it|today)( today)?",
        "(todays )?date( today)?",
        "aaj (ki )?(date|tarikh|tareekh) kya hai",
        "aaj (kaun sa|kaunsa|kya) din hai",
        "आज (की )?(तारीख|तारीख़|डेट) क्या है",
        "आज (कौन सा|कौनसा|क्या) दिन है"
    )

    private fun battery() = rule(
        "get_battery",
        "(whats |what is )?(my |the )?(phone )?battery( level| percentage| percent| status)?",
        "how much (battery|charge) (is )?(left|remaining|do i have( left)?)",
        "(is )?(my |the )?phone charging",
        "(phone ki |meri )?battery (kitni|kitna)( hai| bachi hai| bachi| bacha hai)?",
        "kitni battery( hai| bachi hai| bachi)?",
        "(kitna charge|charge kitna)( hai| bacha hai| bacha)?",
        "(kya )?phone charge ho raha hai( kya)?",
        "(फोन की )?बैटरी कितनी( है| बची है| बची)?",
        "कितनी बैटरी( है| बची है| बची)?",
        "(क्या )?फोन चार्ज हो रहा है( क्या)?"
    )

    private fun storage() = rule(
        "get_storage",
        "how much (free )?(storage|space)( is left| do i have( left)?| is free| is available| left| free)?( on my phone)?",
        "(whats |what is )?(my |the )?(phone )?(free )?storage( space)?( left)?",
        "(phone ka |phone mein )?storage (kitna|kitni)( hai| bacha hai| bacha| khali hai)?",
        "kitna storage( hai| bacha hai| bacha)?",
        "phone (mein|me) kitni jagah (hai|bachi hai)",
        "(फोन का )?स्टोरेज कितना( है| बचा है| बचा)?",
        "कितना स्टोरेज( है| बचा है)?"
    )

    private fun network() = rule(
        "get_network",
        "am i (connected|online)( to (the )?(internet|wifi|wi fi))?",
        "(am i|is my phone|is the phone) (on|connected to) (wifi|wi fi|mobile data|the internet|internet)",
        "(which|what) network am i (on|connected to)",
        "(is )?(the )?internet (working|connected|on)",
        "(kya )?(internet|net|wifi|wi fi) (chal raha|connected|on) hai( kya)?",
        "(क्या )?(इंटरनेट|नेट|वाईफाई) (चल रहा|कनेक्टेड) है( क्या)?"
    )

    private fun nextAlarm() = rule(
        "get_next_alarm",
        "when is my (next )?alarm",
        "(what time is|whats|what is) my (next )?alarm( set for)?",
        "(do i have|is there) an alarm( set)?",
        "(mera |agla )?alarm kitne baje (ka hai|hai|lagaya hai|laga hai)",
        "(mera |agla )?alarm kab (hai|ka hai|bajega)",
        "(मेरा |अगला )?अलार्म (कब|कितने बजे) (है|का है|बजेगा)"
    )

    private fun todayEvents() = rule(
        "get_today_events",
        "(whats|what is) on my (calendar|schedule|agenda)( for)?( today| tomorrow)?",
        "(do i have|what are) (any |my )?(meetings|events|appointments)( today| tomorrow)?",
        "(whats|what is) my (schedule|agenda)( for)?( today| tomorrow)?",
        "(aaj|kal) (ka|ke|ki) (schedule|meeting|meetings|events|calendar)( kya hai| kya hain| kab hai)?",
        "(aaj|kal) (koi )?meeting hai( kya)?",
        "(आज|कल) (का|के|की) (कार्यक्रम|शेड्यूल|मीटिंग|मीटिंग्स|कैलेंडर)( क्या है| क्या हैं)?",
        "(आज|कल) (कोई )?मीटिंग है( क्या)?",
        args = { text -> mapOf("day" to if (TOMORROW.containsMatchIn(text)) "tomorrow" else "today") }
    )

    private val TOMORROW = Regex("(^| )(tomorrow|kal|कल)( |$)")
}
