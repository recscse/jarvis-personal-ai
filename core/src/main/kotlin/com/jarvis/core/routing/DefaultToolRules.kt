package com.jarvis.core.routing

import java.time.LocalTime

/**
 * Baseline phrasing rules for the v1 phone tools in English, Hindi and Hinglish.
 *
 * Patterns run against [normalizeUtterance] output after filler stripping, so they contain no punctuation or
 * apostrophes ("what's" → "whats", "6:30" → "6 30"). They are deliberately narrow: an utterance that does not match
 * exactly goes to the conversation model, which is the safe default. Extend by adding phrasings, never by loosening to
 * substring matches. Order matters: information rules first, then specific control rules, and `open_app` last.
 *
 * @param now clock used to interpret an alarm hour said without am/pm (next occurrence).
 */
object DefaultToolRules {
    fun v1(now: () -> LocalTime = LocalTime::now): List<ToolRule> = listOf(
        time(), date(), battery(), storage(), network(), nextAlarm(), todayEvents(),
        setAlarm(now), setTimer(), torch(), openSettings(), openApp()
    )

    /** v1 plus messages, OTP and notifications. `open_app` must stay last, because it matches almost any "… kholo". */
    fun v2(now: () -> LocalTime = LocalTime::now): List<ToolRule> {
        val base = v1(now)
        check(base.last().modelName == "open_app") { "open_app must be the last v1 rule" }
        return base.dropLast(1) + listOf(readMessages(), getOtp(), readNotifications()) + base.last()
    }

    private fun rule(name: String, vararg patterns: String, args: (MatchResult) -> Map<String, String>? = { emptyMap() }) =
        ToolRule(name, patterns.map { Regex(it) }, args)

    /** The spoken value captured by the named group `slot`, or null when the matched pattern has no such group. */
    private fun MatchResult.slot(): String? =
        runCatching { groups["slot"] }.getOrNull()?.value?.trim()?.takeIf { it.isNotEmpty() }

    // ---- Batch A: phone information ----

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
        args = { match -> mapOf("day" to if (TOMORROW.containsMatchIn(match.value)) "tomorrow" else "today") }
    )

    // ---- Batch B: phone control ----

    private fun setAlarm(now: () -> LocalTime) = rule(
        "set_alarm",
        "(set|put|keep|make) (an |a |the |my )?alarm (for|at) (?<slot>.+)",
        "(wake me up|wake me|get me up) (at|by) (?<slot>.+)",
        "alarm (for|at) (?<slot>.+)",
        "(?<slot>.+?) (ka|ki|ke|wala) alarm (laga do|lagao|laga dena|lagana|set karo|set kar do|set kardo)",
        "alarm (laga do|lagao|set karo|set kar do) (?<slot>.+)",
        "(?<slot>.+?) (baje )?(utha dena|uthana|jaga dena|uthaana)",
        "(?<slot>.+?) (का|के|वाला) अलार्म (लगा दो|लगाओ|लगा देना|सेट करो|सेट कर दो)",
        // Without a time: the router asks "For what time?"
        "(set|put|make) (an |a )?(new )?alarm",
        "(an )?alarm (please|laga do|lagao|set karo|set kar do|lagana hai)",
        "अलार्म (लगा दो|लगाओ|सेट करो|लगाना है)",
        args = { match ->
            val time = match.slot()?.let { SpokenTime.parse(it, now()) }
            if (time == null) emptyMap() else mapOf("time" to time)
        }
    )

    private fun setTimer() = rule(
        "set_timer",
        "(set|start|put|make) (a |an )?timer (for|of) (?<slot>.+)",
        "(set|start|put|make) (a |an )?(?<slot>.+?) timer",
        "timer (for|of) (?<slot>.+)",
        "(?<slot>.+?) (ka|ki|ke) timer (laga do|lagao|set karo|set kar do|start karo|chalu karo|laga dena)",
        "timer (laga do|lagao|set karo|start karo) (?<slot>.+)",
        "(?<slot>.+?) (का|की|के) टाइमर (लगा दो|लगाओ|सेट करो|चालू करो)",
        "(?<slot>.+?) timer",
        // Without a duration: the router asks "For how long?"
        "(set|start|put|make) (a |an )?(new )?timer",
        "timer (please|laga do|lagao|set karo|start karo|chalu karo)",
        "टाइमर (लगा दो|लगाओ|चालू करो)",
        args = { match ->
            val seconds = match.slot()?.let { SpokenDuration.parse(it) }
            if (seconds == null) emptyMap() else mapOf("seconds" to seconds.toString())
        }
    )

    private fun torch() = rule(
        "torch",
        "(turn|switch|put) (?<slot>on|off) (the |my )?(torch|flashlight|flash light|flash)",
        "(turn|switch|put) (the |my )?(torch|flashlight|flash light|flash) (?<slot>on|off)",
        "(torch|flashlight|flash light|flash) (?<slot>on|off)( karo| kar do)?",
        "(torch|flashlight|flash light|flash) (?<slot>jalao|jala do|chalu karo|chala do|band karo|band kar do|bujhao|bujha do)",
        "(टॉर्च|फ्लैशलाइट) (?<slot>जलाओ|जला दो|ऑन करो|चालू करो|बंद करो|बंद कर दो|बुझाओ|ऑफ करो)",
        args = { match ->
            when (match.slot()) {
                "on", "jalao", "jala do", "chalu karo", "chala do", "जलाओ", "जला दो", "ऑन करो", "चालू करो" -> mapOf("on" to "true")
                "off", "band karo", "band kar do", "bujhao", "bujha do", "बंद करो", "बंद कर दो", "बुझाओ", "ऑफ करो" -> mapOf("on" to "false")
                else -> null
            }
        }
    )

    private fun openSettings() = rule(
        "open_settings",
        "(open |go to |show |show me )?(the |my )?(?<slot>$SETTINGS_PAGES) settings( page)?( kholo| khol do| open karo| dikhao)?",
        "(?<slot>$SETTINGS_PAGES) (ki|ke|ka) settings? (kholo|khol do|open karo|dikhao)",
        "(?<slot>$SETTINGS_PAGES_HI) (की )?(सेटिंग|सेटिंग्स) (खोलो|खोल दो|दिखाओ)",
        args = { match -> match.slot()?.let { SETTINGS_ALIASES[it] }?.let { mapOf("page" to it) } }
    )

    private fun openApp() = rule(
        "open_app",
        "(open|launch|start|run) (the |my )?(?<slot>.+?)( app| application)?",
        "(?<slot>.+?)( app)? (kholo|khol do|open karo|open kar do|chalao|chala do|chalu karo|start karo|launch karo)",
        "(?<slot>.+?)( ऐप)? (खोलो|खोल दो|चलाओ|ओपन करो|चालू करो)",
        args = { match ->
            val name = match.slot() ?: return@rule null
            // Long or sentence-like objects ("open a bank account at sbi") are not app names.
            if (name.split(' ').size > MAX_APP_NAME_WORDS) null else mapOf("app" to name)
        }
    )

    // ---- Batch B: messages, OTP, notifications ----

    private const val NEW = "(new |latest |recent |unread )?"

    private fun readMessages() = rule(
        "read_messages",
        "(read|check|show) (me )?(my )?${NEW}(messages|message|texts|text messages|sms)( to me)?",
        "(do i have|have i got|are there) (any )?${NEW}(messages|texts|sms)",
        "(any|got any) ${NEW}(messages|texts|sms)",
        "whats (my |the )?(new|latest|last) (message|text|sms)",
        "read (my )?(last|latest|newest) (message|text|sms)",
        "(read|check|show) (my )?(messages|message|texts|text|sms) from (?<slot>[a-z0-9 ]{1,32})",
        "(any )?(messages|message|texts|text|sms) from (?<slot>[a-z0-9 ]{1,32})",
        "(mere |meri |mera )?(naye |naya |new |latest )?(messages|message|msg|msgs|sms)( ko)? (padho|padh ke sunao|padhkar sunao|sunao|dikhao|check karo)",
        "(mujhe )?(mere |mera )?(naye |naya )?(messages|message|msg|sms) (padh ke sunao|padhkar sunao|sunao)",
        "koi (naya )?(message|msg|sms) aaya( hai)?",
        "(mere |meri )?(messages|message|msg) (kya )?aaye( hain| hai)?",
        "(?<slot>[a-z0-9 ]{1,32}) ka (message|msg|sms) (padho|sunao|dikhao|aaya hai kya)",
        "(मेरे |मेरा )?(नए |नया )?(मैसेज|संदेश|एसएमएस) (प(ढ\u093C?|\u095D)ो|प(ढ\u093C?|\u095D) कर सुनाओ|सुनाओ|दिखाओ|चेक करो)",
        "कोई (नया )?(मैसेज|संदेश|एसएमएस) आया( है)?",
        args = { match -> match.slot()?.let { mapOf("from" to it) } ?: emptyMap() }
    )

    private fun getOtp() = rule(
        "get_otp",
        "(whats|what is) (my |the )?(latest |last |new )?(otp|verification code|code)",
        "(read|tell me|give me|show|check) (me )?(my |the )?(latest |last |new )?(otp|verification code)",
        "(do i have|did i get|have i got|is there) (an |any |a )?(new )?(otp|verification code)",
        "(any|got an?) (new )?(otp|verification code)",
        "(my |the )?(latest |last |new )?(otp|verification code)",
        "(otp|code) (kya|kaun sa) (hai|aaya)",
        "(mera |meri )?(latest |last |naya )?otp (kya hai|padho|sunao|dikhao|check karo)",
        "(mera |meri )?(latest |last |naya )?otp",
        "otp aaya( kya| hai)?",
        "(मेरा |मेरी )?(नया |आखिरी )?(ओटीपी|ओ टी पी) (क्या है|प(ढ\u093C?|\u095D)ो|सुनाओ|दिखाओ)",
        "(मेरा |मेरी )?(ओटीपी|ओ टी पी)",
        "कोई (ओटीपी|ओ टी पी) आया( है)?"
    )

    private fun readNotifications() = rule(
        "read_notifications",
        "(read|check|show) (me )?(my )?(new |latest |recent |unread )?notifications( to me)?",
        "(whats|what is) (in )?(my )?(new |latest )?notifications",
        "(do i have|are there|any) (any )?(new )?notifications",
        "(mere |meri )?(naye |new )?notifications? (padho|sunao|dikhao|check karo|batao)",
        "koi (naya )?notification aaya( hai)?",
        "(मेरे |मेरी )?(नए )?(नोटिफिकेशन|नोटिफ़िकेशन) (प(ढ\u093C?|\u095D)ो|सुनाओ|दिखाओ|बताओ)",
        "कोई (नया )?(नोटिफिकेशन|नोटिफ़िकेशन) आया( है)?"
    )

    private const val MAX_APP_NAME_WORDS = 3
    private const val SETTINGS_PAGES = "wifi|wi fi|bluetooth|display|screen|sound|volume|battery|apps|app|application"
    private const val SETTINGS_PAGES_HI = "वाईफाई|वाई फाई|ब्लूटूथ|डिस्प्ले|साउंड|बैटरी|ऐप"
    private val SETTINGS_ALIASES = mapOf(
        "wifi" to "wifi", "wi fi" to "wifi", "वाईफाई" to "wifi", "वाई फाई" to "wifi",
        "bluetooth" to "bluetooth", "ब्लूटूथ" to "bluetooth",
        "display" to "display", "screen" to "display", "डिस्प्ले" to "display",
        "sound" to "sound", "volume" to "sound", "साउंड" to "sound",
        "battery" to "battery", "बैटरी" to "battery",
        "apps" to "apps", "app" to "apps", "application" to "apps", "ऐप" to "apps"
    )

    private val TOMORROW = Regex("(^| )(tomorrow|kal|कल)( |$)")
}
